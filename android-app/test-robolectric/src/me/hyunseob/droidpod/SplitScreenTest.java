package me.hyunseob.droidpod;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PathMeasure;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowDisplay;
import org.robolectric.shadows.ShadowAccessibilityService;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.util.ReflectionHelpers;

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

    /** One request of a client, as BridgeService runs it. */
    private JSONObject as(String client, String action, String params) throws Exception {
        InputPauseGuard.begin(a.service);
        try {
            return dispatch(action, new JSONObject(params).put(RpcDispatcher.PARAM_CALLER_ID, client));
        } finally {
            InputPauseGuard.end();
        }
    }

    /** The id of LeftAction in a new tree of the left app. */
    private int readsLeftAction(String client) throws Exception {
        return readsLeftAction(client, "\"window\":\"" + APP_A + "\",");
    }

    private int readsLeftAction(String client, String window) throws Exception {
        JSONArray nodes = as(client, "get_tree", "{" + window + "\"format\":\"json\"}").getJSONObject("screen").getJSONArray("nodes");
        for (int i = 0; i < nodes.length(); i++) {
            if ("LeftAction".equals(nodes.getJSONObject(i).optString("text"))) return nodes.getJSONObject(i).getInt("node_id");
        }
        throw new AssertionError(nodes.toString());
    }

    private String clicks(String client, String target) throws Exception {
        JSONObject r = as(client, "click", "{\"return_tree\":false," + target + "}");
        return r.getString("outcome") + r.optString("error_code");
    }

    /** Whoever works in the other half changes nothing in this one. */
    @Test public void idsOfAnEarlierTreeOutliveTheInputsOfAnotherClientBeside() throws Exception {
        String left = "\"window\":\"" + APP_A + "\",", right = "\"window\":\"" + APP_B + "\",\"text\":\"RightAction\"";
        int first = readsLeftAction("a");
        assertEquals("sent", clicks("b", right));
        readsLeftAction("a");
        assertEquals("sent", clicks("b", right));
        assertEquals("sent", clicks("a", left + "\"node_id\":" + first));

        // Its own input ends them wherever it goes, and so does one to that window or to the whole screen.
        String[][] ends = {{"a", left + "\"text\":\"LeftAction\""}, {"a", right}, {"b", left + "\"text\":\"LeftAction\""},
            {"b", "\"text\":\"LeftAction\""}};
        for (String[] end : ends) {
            int before = readsLeftAction("a");
            assertEquals("sent", clicks(end[0], end[1]));
            readsLeftAction("a");
            assertEquals(end[0] + " " + end[1], "not_sentstale_node", clicks("a", left + "\"node_id\":" + before));
        }
    }

    /** Another client that only reads takes nothing back, and each tree ends with the inputs that count for its own client. */
    @Test public void idsOfAnEarlierTreeOutliveTheReadsOfAnotherClient() throws Exception {
        for (boolean whole : new boolean[] {false, true}) {
            String window = whole ? "" : "\"window\":\"" + APP_A + "\",", right = "\"window\":\"" + APP_B + "\",\"text\":\"RightAction\"";
            String press = window + "\"text\":\"LeftAction\"";
            int first = readsLeftAction("a", window), others = readsLeftAction("b", window);
            readsLeftAction("a", window);
            readsLeftAction("a", window);
            assertEquals(window, "sent", clicks("a", window + "\"node_id\":" + first));
            assertEquals(window + "an input to what both saw", "not_sentstale_node", clicks("b", window + "\"node_id\":" + others));

            for (String[] end : new String[][] {{"b", press}, {"a", press}, {"b", "\"text\":\"LeftAction\""}}) {
                first = readsLeftAction("a", window);
                readsLeftAction("b", window);
                assertEquals("sent", clicks(end[0], end[1]));
                readsLeftAction("a", window);
                readsLeftAction("a", window);
                assertEquals(window + end[0], "not_sentstale_node", clicks("a", window + "\"node_id\":" + first));
            }

            others = readsLeftAction("b", window);
            readsLeftAction("a", window);
            assertEquals("an id that b hands on to a", "sent", clicks("a", window + "\"node_id\":" + others));

            // An input beside it ends the trees of the client that sent it, those of the whole screen all.
            first = readsLeftAction("a", window);
            others = readsLeftAction("b", window);
            assertEquals("sent", clicks("b", right));
            readsLeftAction("a", window);
            assertEquals("not_sentstale_node", clicks("b", window + "\"node_id\":" + others));
            assertEquals(whole ? "not_sentstale_node" : "sent", clicks("a", window + "\"node_id\":" + first));
        }
    }

    /** However many windows come and go, every input counts for those it can have changed, and the rest keep their count. */
    @Test public void theCountsOfInputsStayFew() throws Exception {
        InputPauseGuard.begin(a.service);
        long all = InputPauseGuard.inputs(-1, "a"), here = InputPauseGuard.inputs(7, "a");
        for (int i = 0; i < 1000; i++) {
            InputPauseGuard.forWindow(1000 + i, "b");
            InputPauseGuard.beforeInput(a.service);
            long now = InputPauseGuard.inputs(-1, "a");
            assertTrue(all + " then " + now, now > all);
            all = now;
            InputPauseGuard.forWindow(7, "b");
            long before = InputPauseGuard.inputs(7, "a");
            assertTrue(before + " after " + here, before >= here);
            InputPauseGuard.beforeInput(a.service);
            here = InputPauseGuard.inputs(7, "a");
            assertTrue(before + " then " + here, here > before);
            all = InputPauseGuard.inputs(-1, "a");
        }
        java.util.Map<?, ?> counts = ReflectionHelpers.getStaticField(InputPauseGuard.class, "inputs");
        assertTrue("" + counts.size(), counts.size() < 250);
        InputPauseGuard.end();
    }

    /** An input is as recent as its end, and still one input. */
    @Test public void anInputIsRecentFromWhenItIsDone() throws Exception {
        java.util.Map<?, ?> counts = ReflectionHelpers.getStaticField(InputPauseGuard.class, "inputs");
        InputPauseGuard.begin(a.service);
        for (int window : new int[] {7, -1}) {
            InputPauseGuard.forWindow(window, "b");
            InputPauseGuard.beforeInput(a.service);
            long all = InputPauseGuard.inputs(-1, "b"), here = InputPauseGuard.inputs(7, "b");
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(2300));
            assertFalse(InputPauseGuard.inputWithin(2000, 7, "b"));
            InputPauseGuard.inputDone();
            assertTrue(InputPauseGuard.inputWithin(2000, 7, "b"));
            assertEquals("beside", window < 0, InputPauseGuard.inputWithin(2000, 8, "a"));
            assertEquals(all, InputPauseGuard.inputs(-1, "b"));
            assertEquals(here, InputPauseGuard.inputs(7, "b"));
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(2300));
        }
        // What is no longer counted apart is not brought back.
        counts.clear();
        InputPauseGuard.inputDone();
        InputPauseGuard.end();
        InputPauseGuard.inputDone();
        assertEquals(0, counts.size());
    }

    private String gone(Object... others) throws Exception {
        JSONObject r = dispatch("same_window", new JSONObject().put("others", new JSONArray(java.util.Arrays.asList(others))));
        return r.optString("gone", r.optString("error_code"));
    }

    private void launchable(String app) {
        android.content.ComponentName main = new android.content.ComponentName(app, app + ".Main");
        android.content.IntentFilter filter = new android.content.IntentFilter(android.content.Intent.ACTION_MAIN);
        filter.addCategory(android.content.Intent.CATEGORY_LAUNCHER);
        shadowOf(a.service.getPackageManager()).addActivityIfNotPresent(main);
        shadowOf(a.service.getPackageManager()).addIntentFilterForActivity(main, filter);
    }

    private int full(String title, String app) {
        return a.window(AccessibilityWindowInfo.TYPE_APPLICATION, title, new Rect(0, 0, 320, 470),
                Node.of(app, "FrameLayout", 0, 0, 320, 470)).getId();
    }

    /** What a call for the whole screen asks about the locks of others. */
    @Test public void aHalfIsGoneOnceAnotherAppFillsTheScreen() throws Exception {
        launchable(APP_B);
        int left = leftWin.getId();
        assertEquals("[false,false,false,false]", gone(left, "left", APP_A, 999));
        a.clear();
        assertEquals("under the shade", "[false,false,false]", gone(left, "left", APP_A));
        a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "GameB", new Rect(160, 0, 320, 470), Node.of(APP_B, "FrameLayout", 160, 0, 320, 470));
        assertEquals("between two screens", "[false,false,false,false]", gone(left, "left", APP_A, APP_B));
        a.clear();
        full("Allow?", "com.android.permissioncontroller");
        assertEquals("under a prompt", "[false,false,false]", gone(left, "left", APP_A));
        a.clear();
        a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Sure?", new Rect(60, 150, 260, 260), Node.of(APP_B, "FrameLayout", 60, 150, 260, 260));
        full("GameB", APP_B);
        assertEquals("[true,true,true,false,false]", gone(left, "left", APP_A, APP_B, 999));
        JSONObject moved = new JSONObject().put("slot", "left").put("package", APP_B);
        assertEquals("its app fills the screen now", "[false,true]", gone(moved, new JSONObject().put("slot", "left").put("package", APP_A)));
    }

    /** After a fold or a turn nobody knows where the other app was, but it is not where this one is. */
    @Test public void afterAFoldTheOtherAppHoldsNothingOfThisOne() throws Exception {
        launchable(APP_A);
        int right = rightWin.getId();
        dispatch("status", new JSONObject()); // both were listed
        runClock();
        android.view.Display display = ShadowDisplay.getDefaultDisplay();
        int[] size = {240, 600};
        shadowOf(display).setRealWidth(size[0]);
        shadowOf(display).setRealHeight(size[1]);
        a.clear();
        a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "GameA", new Rect(0, 0, size[0], size[1]), Node.of(APP_A, "FrameLayout", 0, 0, size[0], size[1]));
        JSONObject both = new JSONObject().put("slot", "right").put("package", APP_B);
        for (Object name : new Object[] {APP_A, "full"}) assertEquals("[false,false,false,false,true]", same(name, APP_B, right, "right", both, 999));
    }

    @Test public void coordinatesAreScreenPixelsAlsoWithAWindow() throws Exception {
        JSONObject res = runClickWithGesture(new JSONObject().put("window", "right")
                .put("x", 190).put("y", 40).put("return_tree", false), 1);
        assertEquals(res.toString(), "sent", res.getString("outcome"));
        assertEquals(190, res.getInt("x"));
        assertEquals(40, res.getInt("y"));
        ShadowAccessibilityService.GestureDispatch d = shadowOf(a.service).getGesturesDispatched().get(0);
        RectF pathBounds = new RectF();
        d.description().getStroke(0).getPath().computeBounds(pathBounds, true);
        assertEquals(190f, pathBounds.centerX(), 0.5f);
        assertEquals(40f, pathBounds.centerY(), 0.5f);

        // A point outside the window is refused in every space, and the hint says where the window is.
        JSONObject swipe = new JSONObject().put("window", "right").put("x1", 20).put("y1", 40).put("x2", 200).put("y2", 40);
        for (JSONObject r : new JSONObject[] {
                dispatch("click", new JSONObject().put("window", "right").put("x", 20).put("y", 40)),
                dispatch("click", new JSONObject().put("window", "right").put("coord_space", "screen").put("x", 20).put("y", 40)),
                dispatch("click", new JSONObject().put("window", "right").put("coord_space", "window").put("x", 200).put("y", 40)),
                dispatch("scroll", new JSONObject(swipe.toString())), dispatch("drag", new JSONObject(swipe.toString())),
                dispatch("pinch", new JSONObject().put("window", "right").put("scale", 2).put("center_x", 20).put("center_y", 40))}) {
            assertEquals(r.toString(), "out_of_bounds", r.getString("error_code"));
            assertTrue(r.toString(), r.getString("hint").contains("[160,0,320,470] in screen pixels"));
        }
        assertFalse(dispatch("click", new JSONObject().put("x", 999).put("y", 40)).has("hint"));
        // The corner of the window is the origin only when that is asked for.
        for (String space : new String[] {"screen", "window"}) {
            JSONObject r = runClickWithGesture(new JSONObject().put("window", "right").put("coord_space", space)
                    .put("x", space.equals("screen") ? 200 : 40).put("y", 40).put("return_tree", false), space.equals("screen") ? 2 : 3);
            assertEquals(r.toString(), "sent", r.getString("outcome"));
            assertEquals(200, r.getInt("x"));
        }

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

    @Test public void threeAppsOfAFoldSplitAreNamedApart() throws Exception {
        a.clear();
        String[] pkgs = {"com.example.half", "com.example.upper", "com.example.lower"};
        Rect[] places = {new Rect(0, 0, 160, 470), new Rect(160, 0, 320, 233), new Rect(160, 237, 320, 470)};
        for (int i = 0; i < pkgs.length; i++) {
            Rect r = places[i];
            a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "App" + i, r,
                    Node.of(pkgs[i], "FrameLayout", r.left, r.top, r.right, r.bottom).add(
                            Node.of(pkgs[i], "Button", r.left + 10, r.top + 10, r.right - 10, r.top + 60).text("Go").click()));
        }
        String[] slots = {"left", "top_right", "bottom_right"};
        for (int i = 0; i < slots.length; i++) {
            JSONObject tree = dispatch("get_tree", new JSONObject().put("window", slots[i]));
            JSONObject window = tree.getJSONObject("screen").getJSONObject("window");
            assertEquals(pkgs[i], window.getString("package"));
            assertEquals(slots[i], window.getString("slot"));
        }
        assertEquals("window_not_found",
                dispatch("get_tree", new JSONObject().put("window", "floating")).getString("error_code"));
        JSONObject res = runClickWithGesture(new JSONObject().put("window", "bottom_right")
                .put("x", 5).put("y", 3).put("coord_space", "window").put("return_tree", false), 1);
        assertEquals(res.toString(), 165, res.getInt("x"));
        assertEquals(240, res.getInt("y"));
    }

    private String same(Object window, Object... others) throws Exception {
        JSONObject r = dispatch("same_window", new JSONObject().put("window", window)
                .put("others", new JSONArray(java.util.Arrays.asList(others))));
        return r.optString("same", r.optString("error_code"));
    }

    @Test public void windowsAreTheSameUnderEveryName() throws Exception {
        int left = leftWin.getId(), right = rightWin.getId();
        JSONObject bySlot = new JSONObject().put("slot", "right");
        assertEquals("[true,true,true,true]", same("right", right, bySlot, APP_B, new JSONObject().put("id", right)));
        assertEquals("[false,false,false]", same("right", left, "left", APP_A));
        assertEquals("[false,false]", same(APP_A, right, APP_B));
        // tsfunnel leases the window by the id in the answer, whatever name it was asked by.
        for (Object name : new Object[] {"right", bySlot, APP_B, new JSONObject().put("id", right)}) {
            assertEquals(right, dispatch("same_window", new JSONObject().put("window", name)
                    .put("others", new JSONArray())).getInt("id"));
        }
        // One that cannot be placed may be this one.
        assertEquals("[true,true,true]", same("left", 999, "com.absent.app", "floating"));
        assertEquals("window_not_found", same("com.absent.app", "left"));
        assertEquals("invalid_args", same("middle", "left"));
    }

    @Test public void aDialogBelongsToItsHalf() throws Exception {
        int left = leftWin.getId(), right = rightWin.getId();
        dispatch("status", new JSONObject()); // both windows have been listed once
        a.clear();
        a.window(AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER, "Divider", new Rect(150, 200, 170, 260),
                Node.of("com.android.systemui", "FrameLayout", 150, 200, 170, 260));
        int dialog = a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Sure?", new Rect(180, 150, 300, 260),
                Node.of(APP_B, "FrameLayout", 180, 150, 300, 260)).getId();
        a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "GameA", new Rect(0, 0, 150, 470),
                Node.of(APP_A, "FrameLayout", 0, 0, 150, 470));
        // Android does not list the window below the dialog any more.
        assertEquals("[true,true,true,true]", same(dialog, "right", right, APP_B, "floating"));
        assertEquals("[false,false,false,false]", same("left", "right", right, dialog, APP_B));
        // The window that was asked about has to be there, as for the call that follows.
        assertEquals("window_not_found", same(left, "left", dialog));
    }

    @Test public void aHalfThatClosedIsNotTheAppThatTookItsPlace() throws Exception {
        int left = leftWin.getId();
        dispatch("same_window", new JSONObject().put("window", "left").put("others", new JSONArray())); // both were listed
        a.clear();
        int right = a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "GameB", new Rect(0, 0, 320, 470),
                Node.of(APP_B, "FrameLayout", 0, 0, 320, 470)).getId();
        assertEquals("[false,false,false,true]", same(right, "left", left, APP_A, 999));
        // To whoever used it, it is gone, whatever the others hold.
        for (Object name : new Object[] {left, APP_A, "left"}) assertEquals("window_not_found", same(name, right));
    }

    /** The same picture as from a window whose corner is not that of the screen, in every coordinate space. */
    @Test @Config(sdk = 33) public void aZoomedWindowShowsNothingElse() throws Exception {
        PhoneAccessibilityService svc = frameService(splitFrame());
        RpcDispatcher local = new RpcDispatcher(svc);
        JSONObject zoom = local.dispatch("screenshot", new JSONObject().put("window", "right").put("center_x", 300)
                .put("center_y", 100).put("zoom", 2), SystemClock.uptimeMillis() + 5000, "test", 0);
        assertEquals(zoom.toString(), "{\"x\":240,\"y\":0,\"width\":80,\"height\":235,\"coord_space\":\"screen\"}",
                zoom.getJSONObject("crop").toString());
        JSONObject res = local.dispatch("screenshot", new JSONObject().put("window", "right").put("crop", new JSONObject()
                .put("x", 0).put("y", 0).put("width", 100).put("height", 100).put("coord_space", "screen")),
                SystemClock.uptimeMillis() + 5000, "test", 0);
        assertEquals(res.toString(), "out_of_bounds", res.optString("error_code"));
    }

    /** Puts the two halves elsewhere, under the same window ids. */
    private static void move(PhoneAccessibilityService svc, Rect left, Rect right) {
        List<AccessibilityWindowInfo> ws = new java.util.ArrayList<>();
        Rect[] to = {left, right};
        for (int i = 0; i < 2; i++) {
            AccessibilityWindowInfo old = svc.getWindows().get(i), w = AccessibilityWindowInfo.obtain();
            shadowOf(w).setId(old.getId());
            shadowOf(w).setType(AccessibilityWindowInfo.TYPE_APPLICATION);
            shadowOf(w).setBoundsInScreen(to[i]);
            shadowOf(w).setRoot(old.getRoot());
            shadowOf(w).setActive(old.isActive());
            ws.add(w);
        }
        shadowOf(svc).setWindows(ws);
    }

    /** The same window after the divider moved: its app has laid itself out anew. */
    @Test @Config(sdk = 33) public void aPictureOfAHalfIsStaleOnceTheHalfMoved() throws Exception {
        for (boolean whole : new boolean[] {false, true}) {
            FrameService svc = frameService(splitFrame());
            RpcDispatcher local = new RpcDispatcher(svc);
            JSONObject args = new JSONObject();
            if (!whole) args.put("window", "right");
            JSONObject shot = local.dispatch("screenshot", new JSONObject(args.toString()), SystemClock.uptimeMillis() + 5000, "test", 0);
            args.put("x", 5).put("y", 300).put("coord_space", "screenshot")
                    .put("screenshot_id", shot.getString("screenshot_id")).put("return_tree", false);
            move(svc, new Rect(0, 0, 100, 470), new Rect(100, 0, 320, 470));
            JSONObject res = local.dispatch("click", new JSONObject(args.toString()), SystemClock.uptimeMillis() + 5000, "test", 0);
            assertEquals(res.toString(), "stale_screenshot", res.optString("error_code"));
            assertEquals(0, shadowOf(svc).getGesturesDispatched().size());
            // Back where it was, the picture is right again.
            move(svc, new Rect(0, 0, 160, 470), new Rect(160, 0, 320, 470));
            FutureTask<JSONObject> sent = new FutureTask<>(() -> local.dispatch("click", args, SystemClock.uptimeMillis() + 5000, "test", 0));
            new Thread(sent).start();
            for (int i = 0; i < 1000 && !sent.isDone() && shadowOf(svc).getGesturesDispatched().isEmpty(); i++) Thread.sleep(3);
            assertFalse(sent.isDone() ? sent.get().toString() : "", shadowOf(svc).getGesturesDispatched().isEmpty());
            ShadowAccessibilityService.GestureDispatch d = shadowOf(svc).getGesturesDispatched().get(0);
            d.callback().onCompleted(d.description());
            assertEquals("sent", sent.get(3, java.util.concurrent.TimeUnit.SECONDS).getString("outcome"));
        }
    }

    @Test @Config(sdk = 33) public void aHalfThatMovesDuringTheCaptureIsTakenAgain() throws Exception {
        for (boolean restless : new boolean[] {false, true}) {
            FrameService svc = frameService(splitFrame());
            int[] frames = {0};
            svc.onCapture = () -> {
                if (++frames[0] == 1 || restless) move(svc, new Rect(0, 0, 100 + frames[0], 470), new Rect(100 + frames[0], 0, 320, 470));
            };
            JSONObject shot = new RpcDispatcher(svc).dispatch("screenshot", new JSONObject().put("window", "right"),
                    SystemClock.uptimeMillis() + 9000, "test", 0);
            assertEquals(shot.toString(), 2, frames[0]);
            if (restless) assertEquals(shot.toString(), "stale_screenshot", shot.optString("error_code"));
            else assertEquals("[101,0,320,470]", shot.getJSONObject("window").getJSONArray("bounds").toString());
        }
    }

    /** Its id is no other window's, and the client gets the list; a half has its next window, whose picture is taken. */
    @Test @Config(sdk = 33) public void aWindowThatClosesDuringTheCaptureIsLookedUpAgain() throws Exception {
        for (Object name : new Object[] {"id", "right", APP_B}) {
            for (boolean restless : new boolean[] {false, true}) {
                FrameService svc = frameService(splitFrame());
                AccessibilityWindowInfo left = svc.getWindows().get(0), first = svc.getWindows().get(1);
                int[] frames = {0};
                svc.onCapture = () -> {
                    if (++frames[0] > 1 && !restless) return;
                    AccessibilityWindowInfo next = AccessibilityWindowInfo.obtain();
                    shadowOf(next).setId(100 + frames[0]);
                    shadowOf(next).setType(AccessibilityWindowInfo.TYPE_APPLICATION);
                    shadowOf(next).setBoundsInScreen(new Rect(160, 0, 320, 470));
                    shadowOf(next).setRoot(first.getRoot());
                    shadowOf(svc).setWindows(java.util.Arrays.asList(left, next));
                };
                JSONObject shot = new RpcDispatcher(svc).dispatch("screenshot",
                        new JSONObject().put("window", "id".equals(name) ? new JSONObject().put("id", first.getId()) : name),
                        SystemClock.uptimeMillis() + 9000, "test", 0);
                String what = name + " " + restless + ": " + shot.toString().replaceAll("\"base64\":\"[^\"]*", "");
                if ("id".equals(name)) {
                    assertEquals(what, "window_not_found", shot.optString("error_code"));
                    assertEquals(what, 101, shot.getJSONArray("windows").getJSONObject(1).getInt("id"));
                    assertEquals(what, 1, frames[0]);
                } else {
                    assertEquals("never a third one", 2, frames[0]);
                    if (restless) assertEquals(what, "stale_screenshot", shot.optString("error_code"));
                    else assertEquals(what, 101, shot.getJSONObject("window").getInt("id"));
                }
            }
        }
    }

    @Test public void aPictureIsTakenAgainWhenThePhoneTurnedMeanwhile() throws Exception {
        runClock();
        for (boolean restless : new boolean[] {false, true}) {
            FrameService svc = frameService(splitFrame());
            int[] frames = {0};
            svc.onCapture = () -> {
                if (++frames[0] == 1 || restless) shadowOf(ShadowDisplay.getDefaultDisplay()).setRotation(frames[0] % 2);
            };
            JSONObject shot = new RpcDispatcher(svc).dispatch("screenshot", new JSONObject(), SystemClock.uptimeMillis() + 9000, "test", 0);
            assertEquals(shot.toString(), 2, frames[0]);
            if (restless) assertEquals(shot.toString(), "stale_screenshot", shot.optString("error_code"));
            else assertEquals(shot.toString(), 90, shot.getInt("rotation"));
            shadowOf(ShadowDisplay.getDefaultDisplay()).setRotation(0);
        }
    }

    @Test public void statusNamesTheDisplayInUse() throws Exception {
        JSONObject cover = dispatch("status", new JSONObject());
        assertEquals("cover", cover.getString("panel"));
        assertEquals(0, cover.getInt("rotation"));
    }

    @Test @Config(qualifiers = "w800dp-h931dp") public void statusNamesTheInnerDisplay() throws Exception {
        assertEquals("inner", dispatch("status", new JSONObject()).getString("panel"));
    }

    @Test public void aGestureThatWaitedChecksTheScreenAgain() throws Exception {
        Prefs.setSensitiveGuard(TestApp.app(), true);
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, "com.example.vault").commit();
        ReentrantLock queue = ReflectionHelpers.getField(a.service, "gestureLock");
        FutureTask<JSONObject> click = new FutureTask<>(() -> dispatch("click",
                new JSONObject().put("x", 20).put("y", 300).put("return_tree", false)));
        queue.lock();
        try {
            new Thread(click).start();
            long end = System.currentTimeMillis() + 4000;
            while (!queue.hasQueuedThreads() && System.currentTimeMillis() < end) Thread.sleep(2);
            assertTrue("the click waits for the running gesture", queue.hasQueuedThreads());
            a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Vault", new Rect(0, 0, 320, 470),
                    Node.of("com.example.vault", "FrameLayout", 0, 0, 320, 470));
        } finally {
            queue.unlock();
        }
        JSONObject res = click.get(5, TimeUnit.SECONDS);
        assertEquals(res.toString(), "blocked_app", res.getString("error_code"));
        assertEquals("not_sent", res.getString("outcome"));
        assertTrue(shadowOf(a.service).getGesturesDispatched().isEmpty());
        assertFalse("the queue is free again", queue.isLocked());
    }

    // ------------------------------------------------------------ capture pacing

    /** Refuses captures that follow the last accepted one within gapMs, as Android does. */
    public static final class PacedService extends PhoneAccessibilityService {
        volatile long gapMs;
        volatile Runnable onRefusal;
        volatile Runnable onFrame;
        final AtomicInteger refusals = new AtomicInteger();
        final AtomicInteger taken = new AtomicInteger();
        private long lastAccepted;

        @Override public void takeScreenshot(int displayId, java.util.concurrent.Executor executor,
                TakeScreenshotCallback callback) {
            long t = System.nanoTime() / 1_000_000;
            if (lastAccepted != 0 && t - lastAccepted <= gapMs) {
                refusals.incrementAndGet();
                if (onRefusal != null) onRefusal.run();
                executor.execute(() -> callback.onFailure(ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT));
                return;
            }
            lastAccepted = t;
            taken.incrementAndGet();
            super.takeScreenshot(displayId, executor, callback);
        }

        @Override Bitmap screenshotBitmap(ScreenshotResult screenshot, Screenshot shot) {
            android.hardware.HardwareBuffer hb = screenshot.getHardwareBuffer();
            if (hb != null) hb.close();
            if (onFrame != null) onFrame.run();
            return splitFrame();
        }
    }

    private Thread clock;

    /** Robolectric's clock stands still; pacing needs one that runs. */
    private void runClock() {
        clock = new Thread(() -> {
            long at = System.nanoTime();
            try {
                while (true) {
                    Thread.sleep(5);
                    long t = System.nanoTime();
                    ShadowSystemClock.advanceBy(Duration.ofNanos(t - at));
                    at = t;
                }
            } catch (InterruptedException ignored) {
            }
        });
        clock.start();
    }

    @After public void stopClock() throws Exception {
        if (clock == null) return;
        clock.interrupt();
        clock.join();
    }

    private PacedService pacedService(long gapMs) {
        runClock();
        PacedService svc = Robolectric.buildService(PacedService.class).create().get();
        svc.gapMs = gapMs;
        shadowOf(svc).setWindows(a.service.getWindows());
        shadowOf(svc).setRootInActiveWindow(a.service.getRootInActiveWindow());
        PhoneAccessibilityService.instance = svc;
        rpc = new RpcDispatcher(svc);
        return svc;
    }

    @Test @Config(sdk = 34) public void capturesKeepThePauseOfCurrentAndroid() throws Exception {
        // 333 ms on a phone; a little less here, as the test clock moves in steps.
        PacedService svc = pacedService(320);
        for (int i = 0; i < 4; i++) {
            assertEquals("image/jpeg", dispatch("screenshot", new JSONObject()).optString("mime_type"));
        }
        assertEquals("nothing is refused", 0, svc.refusals.get());
        long gap = ReflectionHelpers.getField(svc, "captureGapMs");
        assertEquals("and the pause is not stretched", 334, gap);
    }

    @Test @Config(sdk = 34) public void capturesLearnALongerPause() throws Exception {
        // The first pictures of a run take longer than the pause that is to be learned.
        pacedService(0);
        for (int i = 0; i < 3; i++) dispatch("screenshot", new JSONObject());
        stopClock();
        PacedService svc = pacedService(600);
        assertEquals("image/jpeg", dispatch("screenshot", new JSONObject()).optString("mime_type"));
        assertEquals(0, svc.refusals.get());
        JSONObject second = dispatch("screenshot", new JSONObject());
        assertEquals(second.toString(), "image/jpeg", second.optString("mime_type"));
        int learning = svc.refusals.get();
        assertTrue("the second capture came too soon", learning > 0);
        for (int i = 0; i < 5; i++) {
            assertEquals("image/jpeg", dispatch("screenshot", new JSONObject()).optString("mime_type"));
            // What a slow machine adds to the pause was not learned: one more step can be missing.
            if (i == 2) {
                assertTrue("the pause is known now: " + learning + ", " + svc.refusals.get(), svc.refusals.get() <= learning + 1);
                learning = svc.refusals.get();
            }
        }
        assertEquals("the pause is known now", learning, svc.refusals.get());
    }

    @Test @Config(sdk = 34) public void aCaptureThatIsAlwaysRefusedGivesUp() throws Exception {
        PacedService svc = pacedService(60_000);
        assertEquals("image/jpeg", dispatch("screenshot", new JSONObject()).optString("mime_type"));
        JSONObject res = dispatch("screenshot", new JSONObject());
        assertEquals("screenshot_failed", res.getString("error_code"));
        assertTrue(res.toString(), res.getString("error").contains("too closely"));
        assertTrue("it does not hammer the phone: " + svc.refusals.get(), svc.refusals.get() < 40);
    }

    @Test @Config(sdk = 34) public void aProtectedAppThatOpensDuringTheWaitIsNotCaptured() throws Exception {
        Prefs.setSensitiveGuard(TestApp.app(), true);
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, "com.example.vault").commit();
        PacedService svc = pacedService(60_000);
        assertEquals("image/jpeg", dispatch("screenshot", new JSONObject()).optString("mime_type"));
        A11y vault = new A11y();
        // Android gives no two windows the same id.
        shadowOf(vault.app("Vault", Node.of("com.example.vault", "FrameLayout", 0, 0, 320, 470))).setId(99);
        svc.onRefusal = () -> {
            shadowOf(svc).setWindows(vault.service.getWindows());
            shadowOf(svc).setRootInActiveWindow(vault.service.getRootInActiveWindow());
        };
        JSONObject res = dispatch("screenshot", new JSONObject());
        assertEquals(res.toString(), "blocked_app", res.getString("error_code"));
        assertEquals("no further capture was asked for", 1, svc.refusals.get());
    }

    /** A slow capture ahead takes up the pause Android wants, so there is none left to wait for. */
    @Test @Config(sdk = 34) public void aProtectedAppThatOpensBehindASlowCaptureIsNotCaptured() throws Exception {
        Prefs.setSensitiveGuard(TestApp.app(), true);
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, "com.example.vault").commit();
        PacedService svc = pacedService(320);
        A11y vault = new A11y();
        // Android gives no two windows the same id.
        shadowOf(vault.app("Vault", Node.of("com.example.vault", "FrameLayout", 0, 0, 320, 470))).setId(99);
        ReentrantLock queue = ReflectionHelpers.getField(svc, "captureLock");
        svc.onFrame = () -> {
            try {
                long end = System.currentTimeMillis() + 4000;
                while (!queue.hasQueuedThreads() && System.currentTimeMillis() < end) Thread.sleep(2);
                Thread.sleep(450);
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
            shadowOf(svc).setWindows(vault.service.getWindows());
            shadowOf(svc).setRootInActiveWindow(vault.service.getRootInActiveWindow());
        };
        FutureTask<JSONObject> first = new FutureTask<>(() -> dispatch("screenshot", new JSONObject()));
        FutureTask<JSONObject> second = new FutureTask<>(() -> dispatch("screenshot", new JSONObject()));
        new Thread(first).start();
        long end = System.currentTimeMillis() + 4000;
        while (!queue.isLocked() && System.currentTimeMillis() < end) Thread.sleep(2);
        new Thread(second).start();
        assertEquals("blocked_app", first.get(10, TimeUnit.SECONDS).getString("error_code"));
        assertEquals("blocked_app", second.get(10, TimeUnit.SECONDS).getString("error_code"));
        assertEquals("the second capture was not asked for", 1, svc.taken.get());
    }

    /** Android's answers as a test gives them: every request waits in asked, and none comes by itself. */
    public static final class SilentService extends PhoneAccessibilityService {
        final List<Consumer<ScreenshotResult>> asked = new CopyOnWriteArrayList<>();
        final List<IntConsumer> refusals = new CopyOnWriteArrayList<>();
        final List<Long> askedAt = new CopyOnWriteArrayList<>(), askedNanos = new CopyOnWriteArrayList<>();
        final List<ScreenshotResult> frames = new CopyOnWriteArrayList<>(), read = new CopyOnWriteArrayList<>();
        /** Called with the number of the request, the first is 1. */
        volatile IntConsumer onAsk = n -> {};
        volatile Runnable onRead = () -> {};

        @Override public void takeScreenshot(int displayId, java.util.concurrent.Executor executor,
                TakeScreenshotCallback callback) {
            askedAt.add(SystemClock.uptimeMillis());
            askedNanos.add(System.nanoTime());
            asked.add(r -> executor.execute(() -> callback.onSuccess(r)));
            refusals.add(code -> executor.execute(() -> callback.onFailure(code)));
            onAsk.accept(asked.size());
        }

        void answer(int request) {
            super.takeScreenshot(0, Runnable::run, new TakeScreenshotCallback() {
                @Override public void onSuccess(ScreenshotResult r) {
                    frames.add(r);
                    asked.get(request - 1).accept(r);
                }

                @Override public void onFailure(int errorCode) {
                    throw new AssertionError(errorCode);
                }
            });
        }

        @Override Bitmap screenshotBitmap(ScreenshotResult screenshot, Screenshot shot) {
            read.add(screenshot);
            screenshot.getHardwareBuffer().close();
            onRead.run();
            return splitFrame();
        }

        void assertOnlyRead(int frame) {
            for (ScreenshotResult r : frames) assertTrue("every frame is given back", r.getHardwareBuffer().isClosed());
            assertEquals(List.of(frames.get(frame)), read);
        }
    }

    private SilentService silentService() {
        runClock();
        SilentService svc = Robolectric.buildService(SilentService.class).create().get();
        shadowOf(svc).setWindows(a.service.getWindows());
        shadowOf(svc).setRootInActiveWindow(a.service.getRootInActiveWindow());
        PhoneAccessibilityService.instance = svc;
        rpc = new RpcDispatcher(svc);
        return svc;
    }

    @Test @Config(sdk = 34) public void aPictureThatNeverComesIsAskedForAgain() throws Exception {
        SilentService svc = silentService();
        AgentOverlay overlay = new AgentOverlay(svc);
        ReflectionHelpers.setField(PhoneAccessibilityService.class, svc, "overlay", overlay);
        svc.onAsk = n -> {
            assertTrue("the indicator stays away", ReflectionHelpers.getField(overlay, "suppressed"));
            if (n == 3) svc.answer(n);
        };
        long start = SystemClock.uptimeMillis();
        JSONObject res = dispatch("screenshot", new JSONObject());
        long took = SystemClock.uptimeMillis() - start;
        assertEquals(res.toString(), "image/jpeg", res.optString("mime_type"));
        assertTrue("took " + took, took < 3000);
        assertEquals(3, svc.asked.size());
        assertFalse(ReflectionHelpers.getField(overlay, "suppressed"));
        svc.onAsk = svc::answer;
        assertEquals("image/jpeg", dispatch("screenshot", new JSONObject()).optString("mime_type"));
        for (int i = 1; i < 4; i++) {
            // 333 ms on a phone, see above. The pause before the next picture is worked out with the test's clock,
            // which moves in steps: without it that picture follows at once.
            long gap = TimeUnit.NANOSECONDS.toMillis(svc.askedNanos.get(i) - svc.askedNanos.get(i - 1));
            assertTrue("Android refuses the next after " + gap, gap > (i < 3 ? 333 : 250));
        }
    }

    @Test @Config(sdk = 34) public void theFirstAnswerCountsWhicheverRequestItIsFor() throws Exception {
        SilentService svc = silentService();
        svc.onAsk = n -> {
            if (n < 3) return;
            svc.answer(2);
            svc.answer(3);
        };
        JSONObject res = dispatch("screenshot", new JSONObject());
        assertEquals(res.toString(), "image/jpeg", res.optString("mime_type"));
        svc.answer(1);
        assertEquals(3, svc.frames.size());
        svc.assertOnlyRead(0);
    }

    @Test @Config(sdk = 34) public void aFrameThatIsBeingReadIsNotAskedForAgain() throws Exception {
        SilentService svc = silentService();
        svc.onAsk = svc::answer;
        svc.onRead = () -> {
            long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1200);
            while (System.nanoTime() < end) Thread.onSpinWait();
        };
        assertEquals("image/jpeg", dispatch("screenshot", new JSONObject()).optString("mime_type"));
        assertEquals(1, svc.asked.size());
    }

    @Test @Config(sdk = 34) public void aRepeatThatComesTooSoonIsNoAnswer() throws Exception {
        SilentService svc = silentService();
        svc.onAsk = n -> {
            if (n > 1) svc.refusals.get(n - 1).accept(PhoneAccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT);
            if (n == 3) svc.answer(1);
        };
        assertEquals("image/jpeg", dispatch("screenshot", new JSONObject()).optString("mime_type"));
        svc.assertOnlyRead(0);
        long last = ReflectionHelpers.getField(svc, "lastCaptureAt");
        assertTrue("the pause counts from the one Android took", last < svc.askedAt.get(1));
    }

    /** Whatever else Android gives as the reason holds for the request before, too. */
    @Test @Config(sdk = 34) public void anotherRefusalOfARepeatEndsTheWait() throws Exception {
        SilentService svc = silentService();
        svc.onAsk = n -> {
            if (n == 2) svc.refusals.get(1).accept(PhoneAccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_DISPLAY);
        };
        JSONObject res = dispatch("screenshot", new JSONObject());
        assertEquals(res.toString(), "screenshot_failed", res.getString("error_code"));
        assertTrue(res.toString(), res.getString("error").endsWith("errorCode=4"));
        svc.answer(1);
        assertTrue(svc.frames.get(0).getHardwareBuffer().isClosed());
        assertEquals(List.of(), svc.read);
    }

    @Test @Config(sdk = 34) public void aPictureThatIsNeverAnsweredTimesOut() throws Exception {
        SilentService svc = silentService();
        svc.onAsk = n -> ShadowSystemClock.advanceBy(Duration.ofSeconds(4));
        JSONObject res = rpc.dispatch("screenshot", new JSONObject(), SystemClock.uptimeMillis() + 60_000, "test", 0);
        assertEquals(res.toString(), "screenshot_timeout", res.getString("error_code"));
        assertTrue("asked " + svc.asked.size(), svc.asked.size() > 1);
        svc.answer(2);
        assertTrue(svc.frames.get(0).getHardwareBuffer().isClosed());
        assertEquals(List.of(), svc.read);
    }

    @Test @Config(sdk = 34) public void whatHappensWhileAPictureIsLateIsSeenBeforeTheNextRequest() throws Exception {
        SilentService svc = silentService();
        svc.onAsk = n -> InputPauseGuard.setPaused(TestApp.app(), true);
        assertEquals("paused", dispatch("screenshot", new JSONObject()).getString("error_code"));
        InputPauseGuard.setPaused(TestApp.app(), false);
        svc.onAsk = n -> shadowOf((PowerManager) svc.getSystemService(Context.POWER_SERVICE)).setIsInteractive(false);
        assertEquals("screen_off", dispatch("screenshot", new JSONObject()).getString("error_code"));
        shadowOf((PowerManager) svc.getSystemService(Context.POWER_SERVICE)).setIsInteractive(true);
        Prefs.setSensitiveGuard(TestApp.app(), true);
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, "com.example.vault").commit();
        A11y vault = new A11y();
        shadowOf(vault.app("Vault", Node.of("com.example.vault", "FrameLayout", 0, 0, 320, 470))).setId(99);
        svc.onAsk = n -> {
            if (n == 3) {
                shadowOf(svc).setWindows(vault.service.getWindows());
                shadowOf(svc).setRootInActiveWindow(vault.service.getRootInActiveWindow());
            }
        };
        JSONObject res = dispatch("screenshot", new JSONObject());
        assertEquals(res.toString(), "blocked_app", res.getString("error_code"));
        assertEquals("no further picture was asked for", 3, svc.asked.size());
        assertEquals(List.of(), svc.read);
    }

    // ------------------------------------------------------------ pixels and OCR

    public static final class FrameService extends PhoneAccessibilityService {
        Bitmap frame;
        Runnable onCapture;

        @Override Bitmap captureSoftwareFrame() {
            if (onCapture != null) onCapture.run();
            return frame.copy(Bitmap.Config.ARGB_8888, false);
        }

        @Override Bitmap screenshotBitmap(ScreenshotResult screenshot, Screenshot shot) {
            if (onCapture != null) onCapture.run();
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

    @Test public void pixelSamplingCountsScreenPixelsAndIsGuarded() throws Exception {
        FrameService svc = frameService(splitFrame());
        RpcDispatcher local = new RpcDispatcher(svc);
        JSONObject res = local.dispatch("get_pixels", new JSONObject().put("window", "right")
                .put("points", new JSONArray().put(new JSONObject().put("x", 160).put("y", 0))),
                SystemClock.uptimeMillis() + 5000, "test", 0);
        assertEquals(res.toString(), "points", res.getString("mode"));
        JSONObject c0 = res.getJSONArray("colors").getJSONObject(0);
        assertEquals("#445566", c0.getString("hex"));
        assertEquals(160, c0.getInt("x"));
        assertEquals(0, c0.getInt("y"));
        assertEquals("right", res.getJSONObject("window").getString("slot"));
        JSONObject corner = local.dispatch("get_pixels", new JSONObject().put("window", "right").put("coord_space", "window")
                .put("points", new JSONArray().put(new JSONObject().put("x", 0).put("y", 0))),
                SystemClock.uptimeMillis() + 5000, "test", 0);
        assertEquals(res.toString(), corner.toString());

        JSONObject left = local.dispatch("get_pixels", new JSONObject().put("window", "left")
                .put("points", new JSONArray().put(new JSONObject().put("x", 5).put("y", 5))),
                SystemClock.uptimeMillis() + 5000, "test", 0);
        assertEquals("#112233", left.getJSONArray("colors").getJSONObject(0).getString("hex"));

        JSONObject grid = local.dispatch("get_pixels", new JSONObject().put("window", "right")
                .put("region", new JSONObject().put("x", 160).put("y", 0).put("width", 16).put("height", 8))
                .put("step", 8),
                SystemClock.uptimeMillis() + 5000, "test", 0);
        assertEquals("grid", grid.getString("mode"));
        assertEquals(2, grid.getInt("cols"));
        assertEquals(1, grid.getInt("rows"));
        assertEquals("#445566", grid.getJSONArray("samples").getString(0));
        assertEquals("[160,0,176,8]", grid.getJSONArray("region").toString());

        JSONObject unique = local.dispatch("get_pixels", new JSONObject().put("window", "right")
                .put("region", new JSONObject().put("x", 160).put("y", 0).put("width", 16).put("height", 16))
                .put("step", 4).put("unique", true),
                SystemClock.uptimeMillis() + 5000, "test", 0);
        assertEquals(1, unique.getJSONArray("colors").length());
        assertEquals(16, unique.getJSONArray("colors").getJSONObject(0).getInt("count"));

        JSONObject outside = local.dispatch("get_pixels", new JSONObject().put("window", "right")
                .put("points", new JSONArray().put(new JSONObject().put("x", 20).put("y", 2))),
                SystemClock.uptimeMillis() + 5000, "test", 0);
        assertEquals("out_of_bounds", outside.getString("error_code"));
        for (String action : new String[] {"get_pixels", "ocr"}) {
            JSONObject beside = local.dispatch(action, new JSONObject().put("window", "right")
                    .put("region", new JSONObject().put("x", 0).put("y", 0).put("width", 16).put("height", 16)),
                    SystemClock.uptimeMillis() + 5000, "test", 0);
            assertEquals(beside.toString(), "out_of_bounds", beside.getString("error_code"));
            assertTrue(beside.toString(), beside.getString("hint").contains("[160,0,320,470]"));
        }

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

    /** An app moved over the left and top edge: only what is on the screen is in the picture. */
    @Test @Config(sdk = 34) public void ocrReadsAWindowOverAnyEdge() throws Exception {
        Bitmap frame = Bitmap.createBitmap(320, 470, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(frame);
        c.drawColor(Color.WHITE);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.BLACK);
        p.setTextSize(36);
        c.drawText("Level 42", 15, 100, p);
        FrameService svc = frameService(frame);
        for (Rect bounds : new Rect[] {new Rect(-60, -50, 200, 300), new Rect(10, 20, 380, 500)}) {
            AccessibilityWindowInfo w = AccessibilityWindowInfo.obtain();
            shadowOf(w).setId(77);
            shadowOf(w).setType(AccessibilityWindowInfo.TYPE_APPLICATION);
            shadowOf(w).setBoundsInScreen(bounds);
            shadowOf(svc).setWindows(java.util.Collections.singletonList(w));
            RpcDispatcher local = new RpcDispatcher(svc);
            JSONObject window = new JSONObject().put("id", 77);
            Rect shown = new Rect(bounds);
            assertTrue(shown.intersect(0, 0, 320, 470));
            JSONObject res = local.dispatch("ocr", new JSONObject().put("window", window), SystemClock.uptimeMillis() + 5000, "test", 0);
            assertTrue(res.toString(), res.optString("text").contains("42"));
            assertEquals(new JSONArray().put(shown.left).put(shown.top).put(shown.right).put(shown.bottom).toString(),
                    res.getJSONArray("region").toString());
            assertTrue("bounds are pixels of the screen: " + res, res.getJSONArray("lines").getJSONObject(0)
                    .getJSONArray("bounds").getInt(0) >= 10);
            if (bounds.left >= 0) continue;
            JSONObject part = local.dispatch("ocr", new JSONObject().put("window", window).put("coord_space", "window").put("region", new JSONObject()
                    .put("x", 0).put("y", 0).put("width", 255).put("height", 200)), SystemClock.uptimeMillis() + 5000, "test", 0);
            assertTrue(part.toString(), part.optString("text").contains("42"));
            JSONObject off = local.dispatch("ocr", new JSONObject().put("window", window).put("coord_space", "window").put("region", new JSONObject()
                    .put("x", 0).put("y", 0).put("width", 60).put("height", 200)), SystemClock.uptimeMillis() + 5000, "test", 0);
            assertEquals(off.toString(), "out_of_bounds", off.optString("error_code"));
        }
    }

    @Test public void aFrameOfAnotherLayoutIsRefused() throws Exception {
        JSONObject right = new JSONObject().put("x", 200).put("y", 0).put("width", 100).put("height", 50);
        for (String action : new String[] {"ocr", "get_pixels"}) {
            // Folded while the capture waited: the frame is narrower than the screen was.
            FrameService svc = frameService(Bitmap.createBitmap(150, 470, Bitmap.Config.ARGB_8888));
            RpcDispatcher local = new RpcDispatcher(svc);
            JSONObject whole = new JSONObject().put("x", 0).put("y", 0).put("width", 320).put("height", 470);
            for (JSONObject region : new JSONObject[] {right, whole}) {
                JSONObject res = local.dispatch(action, new JSONObject().put("region", region),
                        SystemClock.uptimeMillis() + 5000, "test", 0);
                assertEquals(action + res, "screenshot_failed", res.optString("error_code"));
            }
            // The split was closed meanwhile: the region would be another part of the app.
            FrameService moved = frameService(splitFrame());
            AccessibilityWindowInfo old = moved.getWindows().get(1), full = AccessibilityWindowInfo.obtain();
            shadowOf(full).setId(old.getId());
            shadowOf(full).setType(AccessibilityWindowInfo.TYPE_APPLICATION);
            shadowOf(full).setBoundsInScreen(new Rect(0, 0, 320, 470));
            moved.onCapture = () -> shadowOf(moved).setWindows(java.util.Collections.singletonList(full));
            JSONObject res = new RpcDispatcher(moved).dispatch(action, new JSONObject().put("window", "right")
                    .put("region", new JSONObject().put("x", 160).put("y", 0).put("width", 50).put("height", 50)),
                    SystemClock.uptimeMillis() + 5000, "test", 0);
            assertEquals(action + res, "screenshot_failed", res.optString("error_code"));
        }
    }

    @Test public void aRegionFarOutsideIsOutOfBounds() throws Exception {
        RpcDispatcher local = new RpcDispatcher(frameService(splitFrame()));
        JSONObject far = new JSONObject().put("x", Integer.MAX_VALUE).put("y", 0).put("width", 1).put("height", 1);
        JSONObject low = new JSONObject().put("x", 0).put("y", Integer.MAX_VALUE).put("width", 1).put("height", 9);
        for (String action : new String[] {"ocr", "get_pixels"}) {
            for (JSONObject region : new JSONObject[] {far, low}) {
                for (String window : new String[] {null, "right"}) {
                    JSONObject res = local.dispatch(action, new JSONObject().put("region", region).put("window", window),
                            SystemClock.uptimeMillis() + 5000, "test", 0);
                    assertEquals(action + res, "out_of_bounds", res.optString("error_code"));
                }
            }
        }
    }

    @Test public void ocrSaysWhenItLeftSomethingOut() throws Exception {
        Bitmap frame = Bitmap.createBitmap(320, 470, Bitmap.Config.ARGB_8888);
        frame.eraseColor(Color.WHITE);
        RpcDispatcher few = new RpcDispatcher(frameService(frame));
        assertFalse(few.dispatch("ocr", new JSONObject(), SystemClock.uptimeMillis() + 5000, "test", 0).has("truncated"));
        for (int y = 0; y < 470; y += 4) {
            for (int x = 0; x < 318; x += 4) {
                frame.setPixel(x, y, Color.BLACK);
                frame.setPixel(x + 1, y, Color.BLACK);
            }
        }
        RpcDispatcher many = new RpcDispatcher(frameService(frame));
        assertTrue(many.dispatch("ocr", new JSONObject(), SystemClock.uptimeMillis() + 5000, "test", 0)
                .getBoolean("truncated"));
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

    /** A list is read in the window that was named, also while the other one is in front or changes. */
    @Test public void readListStaysInItsWindow() throws Exception {
        String list = "android.widget.ListView";
        Node rightList = Node.of(APP_B, list, 160, 0, 320, 470).scroll().add(
                Node.of(APP_B, "android.widget.TextView", 160, 0, 320, 100).text("right one"),
                Node.of(APP_B, "android.widget.TextView", 160, 100, 320, 200).text("right two"));
        rightList.info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
        Node leftList = Node.of(APP_A, list, 0, 0, 160, 470).scroll().add(
                Node.of(APP_A, "android.widget.TextView", 0, 0, 160, 100).text("left one"));
        a.clear();
        leftWin = a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "GameA", new Rect(0, 0, 160, 470), leftList);
        shadowOf(leftWin).setActive(true);
        shadowOf(a.service).setRootInActiveWindow(leftList.info);
        rightWin = a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "GameB", new Rect(160, 0, 320, 470), rightList);

        JSONObject r = dispatch("read_list", new JSONObject().put("window", "right").put("max_scrolls", 0));
        assertEquals(r.toString(), 2, r.getInt("count"));
        assertEquals(APP_B, r.getString("package"));
        assertFalse(r.toString(), r.toString().contains("left one"));
        assertEquals("left one", dispatch("read_list", new JSONObject().put("max_scrolls", 0))
                .getJSONArray("items").getJSONObject(0).getString("text"));

        AtomicInteger scrolls = new AtomicInteger();
        shadowOf(rightList.info).setOnPerformActionListener((action, args) -> {
            scrolls.incrementAndGet();
            // The other half opens another app: that is none of this list's business.
            Node other = Node.of("com.example.other", "FrameLayout", 0, 0, 160, 470);
            shadowOf(leftWin).setRoot(other.info);
            shadowOf(a.service).setRootInActiveWindow(other.info);
            if (scrolls.get() == 2) {
                // Then the named window closes, and an app of the same kind takes its place.
                a.clear();
                a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "New", new Rect(160, 0, 320, 470),
                        Node.of(APP_B, "FrameLayout", 160, 0, 320, 470).add(
                                Node.of(APP_B, "android.widget.TextView", 160, 0, 320, 100).text("not the list")));
            } else {
                rightList.add(Node.of(APP_B, "android.widget.TextView", 160, 200, 320, 300).text("right three"));
            }
            return true;
        });
        Thread clock = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                ShadowSystemClock.advanceBy(Duration.ofMillis(25));
                try {
                    Thread.sleep(2);
                } catch (InterruptedException e) {
                    return;
                }
            }
        });
        clock.start();
        try {
            r = rpc.dispatch("read_list", new JSONObject().put("window", "right").put("max_scrolls", 5)
                    .put("return_tree", true), SystemClock.uptimeMillis() + 60_000, "test", 0);
        } finally {
            clock.interrupt();
            clock.join(1000);
        }
        assertEquals(r.toString(), "window_gone", r.optString("stopped_by"));
        assertEquals(2, r.getInt("scrolls"));
        assertEquals(3, r.getInt("count"));
        assertFalse(r.toString(), r.toString().contains("not the list"));
        assertEquals("window_gone", r.getString("screen_skipped"));
    }

    /** With nothing to scroll in the named window the swipe still goes there, not to the half in front. */
    @Test public void scrollWithoutAListSwipesInItsWindow() throws Exception {
        a.clear();
        Node leftRoot = Node.of(APP_A, "FrameLayout", 0, 0, 400, 800);
        leftWin = a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "GameA", new Rect(0, 0, 400, 800), leftRoot);
        shadowOf(leftWin).setActive(true);
        shadowOf(a.service).setRootInActiveWindow(leftRoot.info);
        Node rightRoot = Node.of(APP_B, "FrameLayout", 60, 100, 320, 470);
        shadowOf(leftWin).setBoundsInScreen(new Rect(0, 0, 60, 470));
        rightWin = a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "GameB", new Rect(60, 100, 320, 470), rightRoot);
        for (String action : new String[] {"scroll", "read_list"}) {
            JSONObject params = new JSONObject().put("window", new JSONObject().put("id", rightWin.getId()));
            if ("read_list".equals(action)) params.put("item_res_id", "row").put("max_scrolls", 1);
            int before = shadowOf(a.service).getGesturesDispatched().size();
            FutureTask<JSONObject> task = new FutureTask<>(
                    () -> rpc.dispatch(action, params, SystemClock.uptimeMillis() + 60_000, "test", 0));
            new Thread(task).start();
            long end = System.currentTimeMillis() + 10_000;
            List<ShadowAccessibilityService.GestureDispatch> all = shadowOf(a.service).getGesturesDispatched();
            while (all.size() == before && !task.isDone() && System.currentTimeMillis() < end) {
                ShadowSystemClock.advanceBy(Duration.ofMillis(25));
                Thread.sleep(2);
            }
            assertTrue(action + " swiped: " + (task.isDone() ? task.get() : ""), all.size() > before);
            RectF path = new RectF();
            all.get(before).description().getStroke(0).getPath().computeBounds(path, true);
            assertTrue(action + " swiped at " + path, path.left > 60 && path.right < 320);
            all.get(before).callback().onCompleted(all.get(before).description());
            while (!task.isDone() && System.currentTimeMillis() < end) {
                ShadowSystemClock.advanceBy(Duration.ofMillis(25));
                Thread.sleep(2);
            }
        }
    }
}
