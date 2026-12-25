package me.hyunseob.droidpod;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.accessibilityservice.GestureDescription;
import android.graphics.PathMeasure;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityWindowInfo;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowAccessibilityService;
import org.robolectric.shadows.ShadowSystemClock;

/** Where the fingers of a pinch go on an unfolded Fold6, and what a picture after it waits for. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w1856dp-h2160dp-mdpi")
public class PinchTest {
    private static final String WEB = "org.browser", MAPS = "org.maps", UI = "com.android.systemui";
    private static final int APP = AccessibilityWindowInfo.TYPE_APPLICATION, SYSTEM = AccessibilityWindowInfo.TYPE_SYSTEM;
    private final Rect page = new Rect(0, 255, 1856, 2013);
    private A11y a;
    private Thread clock;

    @Before public void setup() {
        TestApp.reset();
        A11y.reset();
        a = new A11y();
        PhoneAccessibilityService.instance = a.service;
        a.window(SYSTEM, "Taskbar", new Rect(0, 2013, 1856, 2160), Node.of("org.launcher", "FrameLayout", 0, 2013, 1856, 2160));
        a.window(SYSTEM, "", new Rect(0, 0, 1856, 63), Node.of(UI, "FrameLayout", 0, 0, 1856, 63));
    }

    @After public void stopClock() throws Exception {
        if (clock == null) return;
        clock.interrupt();
        clock.join();
    }

    private static Node view(String cls, Rect r) {
        return Node.of(MAPS, cls, r.left, r.top, r.right, r.bottom);
    }

    private void app(Rect bounds, Node root) {
        AccessibilityWindowInfo w = a.window(APP, "App", bounds, root);
        shadowOf(w).setActive(true);
        shadowOf(w).setFocused(true);
        shadowOf(a.service).setRootInActiveWindow(root.info);
    }

    private void browser() {
        Rect all = new Rect(0, 0, 1856, 2160);
        app(all, view("android.widget.FrameLayout", all).add(
                view("android.widget.EditText", new Rect(0, 129, 1550, 255)).text("http://map").edit(),
                view("android.webkit.WebView", page).add(
                        view("android.view.View", new Rect(0, 255, 1856, 1200)).text("Header"),
                        view("android.widget.Button", new Rect(1250, 650, 1340, 730)).text("Pin").click())));
    }

    private JSONObject dispatch(String action, JSONObject p) throws Exception {
        return new RpcDispatcher(a.service).dispatch(action, p, SystemClock.uptimeMillis() + 9000, "test", 0);
    }

    /** Runs an input and confirms its gestures as Android does. */
    private JSONObject run(String action, JSONObject p) throws Exception {
        List<ShadowAccessibilityService.GestureDispatch> sent = shadowOf(a.service).getGesturesDispatched();
        sent.clear();
        FutureTask<JSONObject> task = new FutureTask<>(() -> dispatch(action, p));
        new Thread(task).start();
        for (int done = 0; !task.isDone(); ) {
            if (sent.size() > done) {
                ShadowAccessibilityService.GestureDispatch d = sent.get(done++);
                d.callback().onCompleted(d.description());
            }
            Thread.sleep(2);
        }
        return task.get(1, TimeUnit.SECONDS);
    }

    private JSONObject pinch(double scale, int x, int y) throws Exception {
        return run("pinch", at(scale, x, y));
    }

    private static JSONObject at(double scale, int x, int y) throws Exception {
        return new JSONObject().put("scale", scale).put("center_x", x).put("center_y", y).put("return_tree", false);
    }

    /** Checks that both fingers stay in area all the way, that the answer names their starts, and returns how much they zoom. */
    private double inside(Rect area, JSONObject res) throws Exception {
        assertEquals(res.toString(), "sent", res.getString("outcome"));
        GestureDescription gd = shadowOf(a.service).getGesturesDispatched().get(0).description();
        float[][] p = new float[4][2];
        for (int finger = 0; finger < 2; finger++) {
            PathMeasure path = new PathMeasure(gd.getStroke(finger).getPath(), false);
            path.getPosTan(0, p[finger], null);
            path.getPosTan(path.getLength(), p[2 + finger], null);
            JSONArray start = res.getJSONArray("fingers").getJSONArray(finger);
            assertEquals(start.getInt(0), p[finger][0], 0.5f);
            assertEquals(start.getInt(1), p[finger][1], 0.5f);
        }
        for (float[] at : p) {
            assertTrue(at[0] + "," + at[1] + " in " + area, area.contains(Math.round(at[0]), Math.round(at[1])));
        }
        return Math.hypot(p[3][0] - p[2][0], p[3][1] - p[2][1]) / Math.hypot(p[1][0] - p[0][0], p[1][1] - p[0][1]);
    }

    private void refused(JSONObject res, Rect area) throws Exception {
        assertEquals(res.toString(), "no_pinch_area", res.getString("error_code"));
        assertEquals("not_sent", res.getString("outcome"));
        JSONArray r = res.getJSONArray("area");
        assertEquals(area, new Rect(r.getInt(0), r.getInt(1), r.getInt(2), r.getInt(3)));
        assertTrue(shadowOf(a.service).getGesturesDispatched().isEmpty());
    }

    @Test public void theFingersStayOnTheWebPage() throws Exception {
        browser();
        // Used to be refused: one finger was put on the status bar.
        JSONObject near = pinch(3, 600, 500);
        assertEquals("the room there is less than asked for, and the answer says so", inside(page, near),
                near.getDouble("reached_scale"), 0.05);
        // Used to put one finger on the address bar, and the page only moved.
        inside(page, pinch(0.25, 1299, 691));
        inside(page, run("pinch", at(0.25, 1299, 691).put("window", MAPS)));
        // Used to end on the taskbar without a word.
        inside(page, pinch(4, 900, 1800));
        JSONObject middle = pinch(4, 928, 1134);
        assertEquals("in the middle there is room for all of it", 4, inside(page, middle), 0.1);
        assertFalse(middle.toString(), middle.has("reached_scale"));
    }

    @Test public void aPinchThatFellShortSaysWhatToDo() throws Exception {
        String advice = "The fingers had no room for more: pinch again to go on, or center farther from the edge.";
        browser();
        runClock();
        for (boolean tree : new boolean[] {false, true}) {
            JSONObject edge = run("pinch", at(3.5, 240, 1000).put("return_tree", tree));
            assertEquals(edge.toString(), 2.48, edge.getDouble("reached_scale"), 0.001);
            assertEquals(edge.toString(), advice, edge.getString("hint"));
            JSONObject out = run("pinch", at(0.2, 240, 1000).put("return_tree", tree));
            assertEquals(out.toString(), 0.4, out.getDouble("reached_scale"), 0.01);
            assertEquals(out.toString(), advice, out.getString("hint"));
            JSONObject middle = run("pinch", at(3.5, 928, 1000).put("return_tree", tree));
            assertFalse(middle.toString(), middle.has("reached_scale") || advice.equals(middle.opt("hint")));
        }
    }

    @Test public void atTheEdgeOfTheWebPageThereIsNoRoom() throws Exception {
        browser();
        refused(pinch(2, 900, 330), page);
        refused(pinch(2, 60, 1000), page);
    }

    @Test public void aMapIsTheViewAndAMarkerIsNot() throws Exception {
        Rect all = new Rect(0, 0, 1856, 2160), map = new Rect(0, 400, 1856, 2013);
        app(all, view("android.widget.FrameLayout", all).add(
                view("android.view.ViewGroup", new Rect(0, 63, 1856, 400)),
                view("android.widget.FrameLayout", new Rect(0, 400, 1856, 2160)).add(
                        view("android.view.View", new Rect(0, 400, 1856, 2160)).desc("Google Map").add(
                                view("android.view.View", new Rect(860, 660, 1000, 800)).desc("Harbour. ").click()))));
        inside(map, pinch(0.25, 928, 730));
        assertTrue("not in the marker", Math.abs(shadowOf(a.service).getGesturesDispatched().size()) == 1
                && inside(map, pinch(2, 928, 730)) > 1.9);
        // The view of an app that calls itself something else may not be what zooms: then the window counts.
        inside(new Rect(0, 63, 1856, 2013), pinch(0.5, 928, 480));
    }

    /** Compose marks the holder of a View as not visible, which hides nothing that is in it. */
    @Test public void theViewIsFoundInAComposeScreen() throws Exception {
        Rect all = new Rect(0, 0, 1856, 2160);
        for (String cls : new String[] {"android.webkit.WebView", "android.view.View"}) {
            a.clear();
            app(all, view("android.widget.FrameLayout", all).add(view("androidx.compose.ui.platform.ComposeView", all).add(
                    view("android.view.View", all).compose().add(
                            view("android.widget.EditText", new Rect(0, 129, 1550, 255)).compose().text("Search").edit(),
                            view("androidx.compose.ui.viewinterop.ViewFactoryHolder", page).invisible().add(view(cls, page))))));
            inside(page, pinch(0.25, 1299, 691));
        }
    }

    @Test public void aNarrowBannerIsNotTheView() throws Exception {
        Rect all = new Rect(0, 0, 1856, 2160);
        app(all, view("android.widget.FrameLayout", all).add(
                view("android.view.SurfaceView", new Rect(0, 63, 1856, 2160)),
                view("android.webkit.WebView", new Rect(500, 1000, 1300, 1070))));
        assertEquals(2, inside(new Rect(0, 63, 1856, 2013), pinch(2, 900, 1030)), 0.1);
    }

    @Test public void theFingersStayInTheHalfOfTheirApp() throws Exception {
        Rect left = new Rect(0, 0, 917, 2160), right = new Rect(939, 0, 1856, 2160);
        app(left, view("android.widget.FrameLayout", left));
        a.window(APP, "Other", right, Node.of(WEB, "android.widget.FrameLayout", 939, 0, 1856, 2160));
        inside(new Rect(0, 63, 917, 2013), pinch(0.3, 700, 1000));
        inside(new Rect(939, 63, 1856, 2013), pinch(0.3, 1150, 1000));
        refused(pinch(0.5, 880, 1000), new Rect(0, 63, 917, 2013));
    }

    /** The middle of the screen is the divider: one finger in each app would scroll both. */
    @Test public void withNothingNamedASplitScreenZoomsTheActiveApp() throws Exception {
        Rect left = new Rect(0, 0, 917, 2160), right = new Rect(939, 0, 1856, 2160);
        a.window(APP, "Other", left, Node.of(WEB, "android.widget.FrameLayout", 0, 0, 917, 2160));
        a.window(AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER, "", new Rect(917, 0, 939, 2160), Node.of(UI, "FrameLayout", 917, 0, 939, 2160));
        app(right, view("android.widget.FrameLayout", right));
        inside(new Rect(939, 63, 1856, 2013), run("pinch", new JSONObject().put("scale", 2).put("return_tree", false)));
    }

    /** A small view leaves so little room that the least movement is more than asked for. */
    @Test public void aSmallZoomOfASmallViewSaysWhatItWas() throws Exception {
        Rect all = new Rect(0, 0, 1856, 2160), small = new Rect(600, 600, 680, 680);
        app(all, view("android.widget.FrameLayout", all).add(view("android.widget.ImageView", small).desc("Photo").click()));
        JSONObject res = run("pinch", new JSONObject().put("scale", 1.1).put("node_id", idOf("Photo")).put("return_tree", false));
        assertEquals(inside(small, res), res.getDouble("reached_scale"), 0.05);
        assertFalse("it was more than asked for: " + res, res.has("hint"));
    }

    @Test public void withoutACenterItIsTheMiddleBetweenTheBars() throws Exception {
        browser();
        JSONObject res = run("pinch", new JSONObject().put("scale", 0.2).put("return_tree", false));
        inside(page, res);
        assertEquals(928, res.getInt("center_x"));
        assertEquals(1038, res.getInt("center_y"));
        // A page that only begins at the middle has no room there: the window counts, as before.
        a.clear();
        Rect all = new Rect(0, 0, 1856, 2160);
        app(all, view("android.widget.FrameLayout", all).add(view("android.webkit.WebView", new Rect(0, 1050, 1856, 2160))));
        inside(all, run("pinch", new JSONObject().put("scale", 2).put("return_tree", false)));
    }

    /** An app with a map that takes no scroll action, below a search field, while the keyboard is at keys. */
    private void mapWithKeyboard(Rect keys) {
        a.clear();
        a.window(AccessibilityWindowInfo.TYPE_INPUT_METHOD, "Keyboard", keys, Node.of("org.keyboard", "FrameLayout", keys.left, keys.top, keys.right, keys.bottom));
        Rect all = new Rect(0, 0, 1856, 2160);
        app(all, view("android.widget.FrameLayout", all).add(
                view("android.widget.EditText", new Rect(0, 129, 1550, 255)).text("Search").edit(),
                view("android.view.View", new Rect(0, 255, 1856, 2160)).desc("Map").click()));
    }

    /** Where a swipe that stands in for a scroll starts and ends, up and down. */
    private float[] swipe(String direction) throws Exception {
        JSONObject res = run("scroll", new JSONObject().put("direction", direction).put("return_tree", false));
        assertEquals(res.toString(), "sent", res.getString("outcome"));
        PathMeasure path = new PathMeasure(shadowOf(a.service).getGesturesDispatched().get(0).description().getStroke(0).getPath(), false);
        float[] from = new float[2], to = new float[2];
        path.getPosTan(0, from, null);
        path.getPosTan(path.getLength(), to, null);
        return new float[] {from[1], to[1]};
    }

    private static JSONObject pinchBy(double scale) throws Exception {
        return new JSONObject().put("scale", scale).put("return_tree", false);
    }

    /** A floating keyboard in the upper part leaves most of the screen free below it. */
    @Test public void aFloatingKeyboardLeavesTheRoomBelowIt() throws Exception {
        Rect keys = new Rect(400, 300, 1400, 900), below = new Rect(0, 900, 1856, 2160), above = new Rect(0, 0, 1856, 300);
        mapWithKeyboard(keys);
        for (String direction : new String[] {"down", "up", "right"}) {
            float[] y = swipe(direction);
            assertTrue(direction + " " + y[0] + " " + y[1], Math.min(y[0], y[1]) > 900);
        }
        inside(below, pinch(2, 928, 1500));
        inside(below, run("pinch", pinchBy(0.5)));
        inside(below, run("pinch", pinchBy(2).put("node_id", idOf("Map"))));
        // A point the caller chose above it counts as well, although there is less room.
        inside(above, pinch(2, 928, 150));
        assertEquals("not on the keys", "no_pinch_area", pinch(2, 928, 600).getString("error_code"));

        // The active app is in the upper half, and so is the larger part of what is free of it.
        a.clear();
        Rect panel = new Rect(400, 800, 1400, 1100), upper = new Rect(0, 0, 1856, 1069), lower = new Rect(0, 1091, 1856, 2160);
        a.window(AccessibilityWindowInfo.TYPE_INPUT_METHOD, "Keyboard", panel, Node.of("org.keyboard", "FrameLayout", 400, 800, 1400, 1100));
        app(upper, view("android.widget.FrameLayout", upper));
        a.window(APP, "Other", lower, Node.of(WEB, "android.widget.FrameLayout", 0, 1091, 1856, 2160));
        inside(new Rect(0, 0, 1856, 800), run("pinch", pinchBy(2)));
    }

    @Test public void aDockedKeyboardLeavesTheRoomAboveIt() throws Exception {
        Rect above = new Rect(0, 0, 1856, 1400);
        for (Rect keys : new Rect[] {new Rect(0, 1400, 1856, 2160), new Rect(0, 1400, 1856, 2003), new Rect(400, 1400, 1400, 2000)}) {
            mapWithKeyboard(keys);
            float[] y = swipe("down");
            assertEquals(1008, y[0], 1);
            assertEquals(392, y[1], 1);
            inside(above, pinch(2, 928, 700));
            inside(above, run("pinch", pinchBy(2)));
        }
        mapWithKeyboard(new Rect(0, 0, 1856, 2160));
        assertEquals("no_scroll_area", run("scroll", new JSONObject().put("direction", "down").put("return_tree", false)).getString("error_code"));
        assertEquals("no_pinch_area", run("pinch", pinchBy(2)).getString("error_code"));
        assertEquals("no_pinch_area", pinch(2, 928, 1000).getString("error_code"));
    }

    /** The wheel of a date is as narrow as its number. Without a keyboard none is to blame when there is no room. */
    @Test public void swipesInANarrowWheel() throws Exception {
        Rect dialog = new Rect(377, 604, 1479, 2034), wheel = new Rect(633, 793, 801, 1266);
        for (int height : new int[] {473, 150}) {
            a.clear();
            wheel.bottom = wheel.top + height;
            Node year = view("android.widget.NumberPicker", wheel).desc("Year");
            year.info.setScrollable(true);
            app(dialog, view("android.widget.FrameLayout", dialog).add(year));
            // Here the clock has to go on: the wait after a step goes by it.
            Thread clock = new Thread(() -> {
                for (; !Thread.currentThread().isInterrupted(); Thread.yield()) {
                    ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(1));
                    java.util.concurrent.locks.LockSupport.parkNanos(200_000);
                }
            });
            clock.start();
            JSONObject r;
            try {
                r = run("scroll", new JSONObject().put("node_id", idOf("Year")).put("direction", "up").put("return_tree", false));
            } finally {
                clock.interrupt();
                clock.join(1000);
            }
            if (height == 473) {
                assertEquals(r.toString(), "sent", r.getString("outcome"));
                continue;
            }
            assertEquals(r.toString(), "no_scroll_area", r.optString("error_code"));
            assertFalse(r.toString(), r.getString("error").contains("keyboard"));
        }
    }

    private int idOf(String desc) throws Exception {
        JSONArray nodes = a.service.captureScreen(new JSONObject().put("format", "json")).getJSONArray("nodes");
        for (int i = 0; i < nodes.length(); i++) {
            if (desc.equals(nodes.getJSONObject(i).optString("desc"))) return nodes.getJSONObject(i).getInt("node_id");
        }
        throw new AssertionError(desc + " is not in the tree");
    }

    @Test public void aNodeIsClearOfTheBarsToo() throws Exception {
        Rect all = new Rect(0, 0, 1856, 2160);
        app(all, view("android.widget.FrameLayout", all).add(view("android.widget.ImageView", all).desc("Photo").click()));
        inside(new Rect(0, 63, 1856, 2013), run("pinch", new JSONObject().put("scale", 9).put("node_id", idOf("Photo")).put("return_tree", false)));
    }

    @Test public void aBarSaysThatItIsOne() throws Exception {
        browser();
        JSONObject bar = dispatch("click", new JSONObject().put("x", 600).put("y", 30).put("return_tree", false));
        assertEquals("obscured", bar.getString("error_code"));
        assertTrue(bar.toString(), bar.getJSONObject("covered_by").getBoolean("bar"));
        // A heads-up notification goes away.
        a.clear();
        a.window(SYSTEM, "", new Rect(330, 0, 1526, 300), Node.of(UI, "FrameLayout", 330, 0, 1526, 300));
        browser();
        JSONObject note = dispatch("click", new JSONObject().put("x", 600).put("y", 30).put("return_tree", false));
        assertEquals("obscured", note.getString("error_code"));
        assertFalse(note.toString(), note.getJSONObject("covered_by").has("bar"));
    }

    // ------------------------------------------------------------ the picture that comes with it

    /** Runs the clock of the phone with the real one. */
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

    private long took(String action, JSONObject p) throws Exception {
        long t = SystemClock.uptimeMillis();
        JSONObject res = run(action, p);
        assertEquals(res.toString(), "sent", res.getString("outcome"));
        assertEquals(res.toString(), p.optBoolean("return_tree", true), res.has("screen"));
        return SystemClock.uptimeMillis() - t;
    }

    @Test public void aPictureOfAMovedMapTakesItsTime() throws Exception {
        browser();
        runClock();
        JSONObject drag = new JSONObject().put("x1", 900).put("y1", 900).put("x2", 700).put("y2", 900)
                .put("hold_ms", 0).put("return_tree", false);
        JSONObject click = new JSONObject().put("x", 900).put("y", 900).put("return_tree", false);
        took("pinch", at(2, 900, 1000));
        String[][] moves = {{"pinch", at(2, 900, 1000).toString()}, {"drag", drag.toString()}};
        for (String[] m : moves) {
            assertTrue(m[0] + " without a picture", took(m[0], new JSONObject(m[1])) < 500);
            for (String settle : new String[] {"normal", "fast"}) {
                long ms = took(m[0], new JSONObject(m[1]).put("return_screenshot", true).put("settle", settle));
                assertTrue(m[0] + " " + settle + " " + ms, ms >= 680 && ms < 1500);
            }
            long tree = took(m[0], new JSONObject(m[1]).put("return_screenshot", true).put("return_tree", true));
            assertTrue(m[0] + " with the tree " + tree, tree >= 680);
            long none = took(m[0], new JSONObject(m[1]).put("return_screenshot", true).put("settle", "none"));
            assertTrue(m[0] + " none " + none, none < 500);
        }
        long tap = took("click", click.put("return_screenshot", true));
        assertTrue("a click " + tap, tap >= 680 && tap < 1500);
        tap = took("click", click.put("settle", "fast"));
        assertTrue("a click that is to be fast " + tap, tap < 500);
    }
}
