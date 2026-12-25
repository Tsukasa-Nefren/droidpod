package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.graphics.Rect;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityRecord;
import android.view.accessibility.AccessibilityWindowInfo;
import java.time.Duration;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.util.ReflectionHelpers;

/** With apps side by side, settling watches the window a call is about and not what moves beside it. */
@RunWith(RobolectricTestRunner.class)
public class SettleWindowTest {
    private static final String LEFT = "com.example.left", RIGHT = "com.example.right";
    /** Longer than any settling that had nothing to wait for, shorter than one that ran to its end. */
    private static final int SOON = 900;

    private Thread ticker;
    private volatile boolean ticking;
    private volatile Runnable onTick;
    private volatile Throwable tickFailure;
    private A11y a;
    private Node leftItem, rightItem, leftRoot, rightRoot;
    private AccessibilityWindowInfo left, right;

    @Before
    public void splitScreen() {
        TestApp.reset();
        A11y.reset();
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5));
        ticking = true;
        // The clock runs with the wall clock, as on a phone.
        ticker = new Thread(() -> {
            long last = System.nanoTime();
            while (ticking) {
                try {
                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    return;
                }
                long ms = (System.nanoTime() - last) / 1_000_000L;
                last += ms * 1_000_000L;
                ShadowSystemClock.advanceBy(Duration.ofMillis(ms));
                Runnable r = onTick;
                try {
                    if (r != null) r.run();
                } catch (Throwable t) {
                    tickFailure = t;
                }
            }
        });
        ticker.setDaemon(true);
        ticker.start();
        split(LEFT, RIGHT, true);
    }

    @After
    public void stop() throws Exception {
        onTick = null;
        ticking = false;
        ticker.join(1000);
        if (tickFailure != null) throw new AssertionError(tickFailure);
    }

    private void split(String leftApp, String rightApp, boolean divider) {
        a = new A11y();
        PhoneAccessibilityService.instance = a.service;
        leftItem = Node.of(leftApp, "android.widget.Button", 10, 100, 150, 160).click().text("LeftItem");
        rightItem = Node.of(rightApp, "android.widget.Button", 170, 100, 310, 160).click().text("RightItem");
        leftRoot = Node.of(leftApp, "android.widget.FrameLayout", 0, 0, 157, 470).add(leftItem);
        rightRoot = Node.of(rightApp, "android.widget.FrameLayout", 163, 0, 320, 470).add(rightItem);
        left = a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Left", new Rect(0, 0, 157, 470), leftRoot);
        right = a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Right", new Rect(163, 0, 320, 470), rightRoot);
        if (divider) a.window(AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER, "", new Rect(157, 0, 163, 470), null);
        activate(right, rightRoot);
    }

    private void activate(AccessibilityWindowInfo w, Node root) {
        for (AccessibilityWindowInfo other : new AccessibilityWindowInfo[] {left, right, w}) {
            shadowOf(other).setActive(other == w);
            shadowOf(other).setFocused(other == w);
        }
        shadowOf(a.service).setRootInActiveWindow(root.info);
    }

    /** An event as it comes from a window; -1 is what Android gives when it knows none. */
    private void event(int type, int windowId) {
        event(type, windowId, 0);
    }

    private void event(int type, int windowId, int windowChanges) {
        AccessibilityEvent ev = AccessibilityEvent.obtain(type);
        ReflectionHelpers.setField(AccessibilityEvent.class, ev, "mWindowChangeTypes", windowChanges);
        ReflectionHelpers.setField(AccessibilityRecord.class, ev, "mSourceWindowId", windowId);
        assertEquals(windowId, ev.getWindowId());
        a.service.onAccessibilityEvent(ev);
    }

    /** Moves and scrolls the right app without an end. */
    private void rightIsBusy() {
        int top = 100 + (int) (SystemClock.uptimeMillis() % 300);
        rightItem.info.setBoundsInScreen(new Rect(170, top, 310, top + 60));
        event(AccessibilityEvent.TYPE_VIEW_SCROLLED, right.getId());
    }

    /** Where a sheet is that slides from 400 to 100 within lastsMs. */
    private static void slide(Node n, long startedAt, int lastsMs) {
        long t = Math.min(lastsMs, SystemClock.uptimeMillis() - startedAt);
        int top = 400 - (int) (300 * t / lastsMs);
        n.info.setBoundsInScreen(new Rect(10, top, 150, top + 60));
    }

    private static JSONObject params(Object window, String settle) throws Exception {
        JSONObject p = new JSONObject().put("format", "json");
        if (window != null) p.put("window", window);
        if (settle != null) p.put("settle", settle);
        return p;
    }

    private JSONObject answer;

    /** How long an input in the window that p names takes from here on, and what it answers. */
    private long finish(JSONObject p) throws Exception {
        AccessibilityWindowInfo w = p.has("window") ? left : null;
        PhoneAccessibilityService.Snapshot before = ReflectionHelpers.callInstanceMethod(a.service, "snapshotFor",
                ReflectionHelpers.ClassParameter.from(AccessibilityWindowInfo.class, w));
        long at = SystemClock.uptimeMillis();
        answer = new JSONObject();
        a.service.finishAction(answer, before, at, p);
        return SystemClock.uptimeMillis() - at;
    }

    private static int topOf(JSONObject screen, String text) throws Exception {
        JSONArray nodes = screen.getJSONArray("nodes");
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.getJSONObject(i);
            if (text.equals(n.optString("text"))) return n.getJSONArray("bounds").getInt(1);
        }
        throw new AssertionError(text + " is not in " + nodes);
    }

    @Test
    public void whatMovesBesideTheNamedWindowIsNotWaitedFor() throws Exception {
        onTick = this::rightIsBusy;
        for (boolean rightInFront : new boolean[] {true, false}) {
            activate(rightInFront ? right : left, rightInFront ? rightRoot : leftRoot);
            for (Object window : new Object[] {"left", left.getId(), LEFT}) {
                long ms = finish(params(window, null));
                assertTrue(window + " took " + ms + " ms", ms >= 200 && ms < SOON);
            }
            long ms = finish(params("left", "fast"));
            assertTrue("fast took " + ms + " ms", ms < 500);
        }
        // Without a window the whole screen counts, as ever.
        long ms = finish(params(null, null));
        assertTrue("took " + ms + " ms", ms >= 1700);
    }

    @Test
    public void readsScrollsAndFailuresAreAboutTheirWindowToo() throws Exception {
        leftRoot.scroll();
        shadowOf(leftRoot.info).setOnPerformActionListener((action, args) -> true);
        leftRoot.info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
        onTick = this::rightIsBusy;
        Thread.sleep(50);
        long t0 = SystemClock.uptimeMillis();
        a.service.getTree(params("left", null));
        long tree = SystemClock.uptimeMillis();
        a.service.find(new JSONObject("{\"text\":\"LeftItem\",\"window\":\"left\"}"));
        long find = SystemClock.uptimeMillis();
        a.service.waitFor(new JSONObject("{\"text\":\"LeftItem\",\"window\":\"left\"}"), find + 10_000);
        long wait = SystemClock.uptimeMillis();
        a.service.captureAfterFailure(new JSONObject(), params("left", null), null);
        long failure = SystemClock.uptimeMillis();
        a.service.scroll(new JSONObject("{\"window\":\"left\",\"settle\":\"fast\",\"return_tree\":false}"), failure + 10_000);
        long scroll = SystemClock.uptimeMillis();
        String took = "tree " + (tree - t0) + ", find " + (find - tree) + ", wait " + (wait - find) + ", failure "
                + (failure - wait) + ", scroll " + (scroll - failure);
        assertTrue(took, tree - t0 < 250 && find - tree < 250 && wait - find < 250);
        assertTrue(took, failure - wait < 500 && scroll - failure < 330);
    }

    @Test
    public void aNodeNamesItsWindow() throws Exception {
        shadowOf(leftItem.info).setOnPerformActionListener((action, args) -> true);
        int id = a.service.captureScreen(params("left", null)).getJSONArray("nodes").getJSONObject(0).getInt("node_id");
        onTick = this::rightIsBusy;
        long t0 = SystemClock.uptimeMillis();
        JSONObject r = a.service.click(new JSONObject().put("node_id", id));
        long ms = SystemClock.uptimeMillis() - t0;
        assertEquals(BridgeException.SENT, r.getString("outcome"));
        assertTrue("took " + ms + " ms", ms < SOON + 200);
    }

    @Test
    public void theNamedWindowIsWatchedWhileAnotherIsInFront() throws Exception {
        // Nothing but the bounds of the views tells that the sheet is still on its way.
        long start = SystemClock.uptimeMillis();
        onTick = () -> slide(leftItem, start, 1000);
        long ms = finish(params("left", null));
        assertEquals("after " + ms + " ms", 100, topOf(answer.getJSONObject("screen"), "LeftItem"));
    }

    @Test
    public void eventsOfUnknownWindowsStillCount() throws Exception {
        // A dialog, a menu or the keyboard the input opened; and Android without an answer.
        for (int id : new int[] {77, -1}) {
            long start = SystemClock.uptimeMillis();
            onTick = () -> {
                if (SystemClock.uptimeMillis() - start < 700) event(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, id);
            };
            long ms = finish(params("left", null));
            assertTrue("window " + id + " took " + ms + " ms", ms >= 850 && ms < 1600);
        }
    }

    @Test
    public void theFocusThatComesAndGoesIsNoUnrest() throws Exception {
        // Each touch in the right app takes the focus and the top layer from the left one.
        onTick = () -> {
            event(AccessibilityEvent.TYPE_WINDOWS_CHANGED, left.getId(),
                    AccessibilityEvent.WINDOWS_CHANGE_ACTIVE | AccessibilityEvent.WINDOWS_CHANGE_FOCUSED);
            event(AccessibilityEvent.TYPE_WINDOWS_CHANGED, left.getId(), AccessibilityEvent.WINDOWS_CHANGE_LAYER);
        };
        long ms = finish(params("left", null));
        assertTrue("took " + ms + " ms", ms < SOON);
        // Another size is something else.
        long start = SystemClock.uptimeMillis();
        onTick = () -> {
            if (SystemClock.uptimeMillis() - start > 700) return;
            event(AccessibilityEvent.TYPE_WINDOWS_CHANGED, left.getId(),
                    AccessibilityEvent.WINDOWS_CHANGE_BOUNDS | AccessibilityEvent.WINDOWS_CHANGE_LAYER);
        };
        ms = finish(params("left", null));
        assertTrue("took " + ms + " ms", ms >= 850);
    }

    @Test
    public void theNextScreenOfTheAppIsWaitedForInPlaceOfItsWindow() throws Exception {
        for (Object window : new Object[] {"left", left.getId()}) {
            split(LEFT, RIGHT, true);
            Node item = Node.of(LEFT, "android.widget.Button", 10, 400, 150, 460).click().text("NextItem");
            Node next = Node.of(LEFT, "android.widget.FrameLayout", 0, 0, 157, 470).add(item);
            long start = SystemClock.uptimeMillis();
            boolean[] there = {false};
            onTick = () -> {
                rightIsBusy();
                if (!there[0] && SystemClock.uptimeMillis() - start > 100) {
                    a.clear();
                    a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Next", new Rect(0, 0, 157, 470), next);
                    right = a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Right", new Rect(163, 0, 320, 470), rightRoot);
                    // The same window as before, which the test's list gave a new id.
                    shadowOf(right).setId(2);
                    shadowOf(right).setActive(true);
                    shadowOf(a.service).setRootInActiveWindow(rightRoot.info);
                    a.window(AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER, "", new Rect(157, 0, 163, 470), null);
                    there[0] = true;
                }
                slide(item, start, 900);
            };
            long ms = finish(params(window, null));
            assertTrue(window + " took " + ms + " ms", ms < 1600);
            assertEquals(window + " after " + ms + " ms", 100, topOf(answer.getJSONObject("screen"), "NextItem"));
        }
    }

    /** Android cuts the place of a window that slides into its half off at the edge, and tells it anew only now and then. */
    @Test
    public void aWindowThatSlidesIntoItsHalfIsWaitedFor() throws Exception {
        for (Object window : new Object[] {"left", left.getId()}) {
            for (int from : new int[] {110, -90}) {
                split(LEFT, RIGHT, true);
                Node item = Node.of(LEFT, "android.widget.Button", from + 10, 100, from + 150, 160).click().text("NextItem");
                Node next = Node.of(LEFT, "android.widget.FrameLayout", from, 0, from + 157, 470).add(item);
                long start = SystemClock.uptimeMillis();
                int[] step = {0};
                onTick = () -> {
                    long t = SystemClock.uptimeMillis() - start;
                    if (step[0] == 0 && t > 60) {
                        step[0] = inPlaceOfLeft(LEFT, next);
                        a.service.getWindows().stream().filter(w -> w.getRoot() != null && w.getRoot().equals(next.info))
                                .forEach(w -> shadowOf(w).setBoundsInScreen(new Rect(Math.max(0, from), 0, Math.min(157, from + 157), 470)));
                    }
                    if (step[0] == 1 && t > 800) {
                        next.info.setBoundsInScreen(new Rect(0, 0, 157, 470));
                        item.info.setBoundsInScreen(new Rect(10, 100, 150, 160));
                        step[0] = 1 + inPlaceOfLeft(LEFT, next);
                    }
                };
                long ms = finish(params(window, null));
                assertTrue("took " + ms + " ms", ms >= 750 && ms < 1700);
                assertTrue(answer.toString(), answer.getJSONObject("screen").toString().contains("[10,100,150,160]"));
            }
        }
    }

    /** A look that begins while the window slides waits as well: its place then is no place to rest. */
    @Test
    public void aLookAtAWindowThatSlidesWaitsForIt() throws Exception {
        for (String call : new String[] {"wait", "tree"}) {
            for (int from : new int[] {110, -90}) {
                split(LEFT, RIGHT, true);
                Node item = Node.of(LEFT, "android.widget.Button", from + 10, 100, from + 150, 160).click().text("NextItem");
                Node next = Node.of(LEFT, "android.widget.FrameLayout", from, 0, from + 157, 470).add(item);
                inPlaceOfLeft(LEFT, next);
                a.service.getWindows().stream().filter(w -> w.getRoot() != null && w.getRoot().equals(next.info))
                        .forEach(w -> shadowOf(w).setBoundsInScreen(new Rect(Math.max(0, from), 0, Math.min(157, from + 157), 470)));
                long start = SystemClock.uptimeMillis();
                boolean[] rests = {false};
                onTick = () -> {
                    if (rests[0] || SystemClock.uptimeMillis() - start < 500) return;
                    rests[0] = true;
                    next.info.setBoundsInScreen(new Rect(0, 0, 157, 470));
                    item.info.setBoundsInScreen(new Rect(10, 100, 150, 160));
                    inPlaceOfLeft(LEFT, next);
                };
                JSONObject out = call.equals("wait")
                        ? a.service.waitFor(new JSONObject().put("text", "NextItem").put("window", LEFT), start + 10_000)
                        : a.service.getTree(params(LEFT, "normal"));
                long ms = SystemClock.uptimeMillis() - start;
                onTick = null;
                assertTrue(call + " after " + ms + " ms: " + out, rests[0] && ms < 1400);
                assertTrue(call + ": " + out, out.toString().contains("[10,100,150,160]"));
            }
        }
    }

    @Test
    public void theGapBeforeTheNextWindowIsNotTheEnd() throws Exception {
        Node item = Node.of(LEFT, "android.widget.Button", 10, 100, 150, 160).click().text("NextItem");
        Node next = Node.of(LEFT, "android.widget.FrameLayout", 0, 0, 157, 470).add(item);
        for (boolean listedFirst : new boolean[] {false, true}) {
            split(LEFT, RIGHT, true);
            long start = SystemClock.uptimeMillis();
            int[] step = {0};
            onTick = () -> {
                long t = SystemClock.uptimeMillis() - start;
                if (step[0] == 0 && t > 60) step[0] = inPlaceOfLeft(listedFirst ? LEFT : null, null);
                if (step[0] == 1 && t > 900) step[0] = 1 + inPlaceOfLeft(LEFT, next);
                rightIsBusy();
            };
            long ms = finish(params("left", null));
            assertTrue("took " + ms + " ms", ms < 1600);
            assertTrue(answer.toString(), answer.has("screen"));
            assertEquals(100, topOf(answer.getJSONObject("screen"), "NextItem"));
        }
    }

    @Test
    public void whatHidesTheWindowIsNoGap() throws Exception {
        Node item = Node.of(LEFT, "android.widget.Button", 90, 20, 150, 60).click().text("MenuItem");
        Node menu = Node.of(LEFT, "android.widget.FrameLayout", 90, 10, 150, 90).add(item);
        // Android lists neither the app under the shade nor the one under a menu, which is small and in a corner.
        for (boolean shade : new boolean[] {true, false}) {
            split(LEFT, RIGHT, true);
            long start = SystemClock.uptimeMillis();
            boolean[] there = {false};
            onTick = () -> {
                if (!there[0] && SystemClock.uptimeMillis() - start > 60) {
                    if (shade) {
                        a.clear();
                        a.window(AccessibilityWindowInfo.TYPE_SYSTEM, "Shade", new Rect(0, 0, 320, 470), null);
                    } else {
                        inPlaceOfLeft(null, null);
                        a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Menu", new Rect(90, 10, 150, 90), menu);
                    }
                    there[0] = true;
                }
                if (!shade) rightIsBusy();
            };
            long ms = finish(params(left.getId(), null));
            assertTrue((shade ? "shade" : "menu") + " took " + ms + " ms", ms < SOON);
            if (!shade) assertTrue(answer.toString(), answer.toString().contains("MenuItem"));
        }
    }

    @Test
    public void aPlaceThatStaysEmptyIsGivenUp() throws Exception {
        long start = SystemClock.uptimeMillis();
        boolean[] gone = {false};
        onTick = () -> {
            if (!gone[0] && SystemClock.uptimeMillis() - start > 60) {
                inPlaceOfLeft(null, null);
                gone[0] = true;
            }
            rightIsBusy();
        };
        long ms = finish(params(left.getId(), null));
        assertTrue("took " + ms + " ms", ms > 1000 && ms < 1600);
        assertTrue(answer.toString(), answer.getBoolean("window_gone"));
    }

    /** The left window is gone; app null: with nothing in its place yet. */
    private int inPlaceOfLeft(String app, Node root) {
        a.clear();
        if (app != null) a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Next", new Rect(0, 0, 157, 470), root);
        right = a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Right", new Rect(163, 0, 320, 470), rightRoot);
        // The same window as before, which the test's list gave a new id.
        shadowOf(right).setId(2);
        shadowOf(right).setActive(true);
        shadowOf(a.service).setRootInActiveWindow(rightRoot.info);
        a.window(AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER, "", new Rect(157, 0, 163, 470), null);
        return 1;
    }

    @Test
    public void aWindowThatIsGoneDoesNotCostTheWholeWait() throws Exception {
        long start = SystemClock.uptimeMillis();
        boolean[] gone = {false};
        onTick = () -> {
            if (!gone[0] && SystemClock.uptimeMillis() - start > 60) {
                a.clear();
                right = a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Right", new Rect(0, 0, 320, 470), rightRoot);
                shadowOf(right).setId(2);
                shadowOf(right).setActive(true);
                shadowOf(a.service).setRootInActiveWindow(rightRoot.info);
                gone[0] = true;
            }
            rightIsBusy();
        };
        long ms = finish(params(left.getId(), null));
        assertTrue("took " + ms + " ms", ms < SOON);
        assertTrue(answer.toString(), answer.getBoolean("window_gone"));
    }

    @Test
    public void anAppsOwnSecondPageCountsAsItsOwn() throws Exception {
        // Two pages of one app side by side, without a divider: what is tapped in one shows in the other.
        split(LEFT, LEFT, false);
        long start = SystemClock.uptimeMillis();
        onTick = () -> {
            if (SystemClock.uptimeMillis() - start < 700) rightIsBusy();
        };
        long ms = finish(params(left.getId(), null));
        assertTrue("took " + ms + " ms", ms >= 850);
        // Divided it is the same app twice, and somebody else's work.
        split(LEFT, LEFT, true);
        onTick = this::rightIsBusy;
        ms = finish(params("left", null));
        assertTrue("took " + ms + " ms", ms < SOON);
    }

    @Test
    public void aWindowPastTheEdgeIsWaitedForUnlessItRestsThere() throws Exception {
        shadowOf(left).setBoundsInScreen(new Rect(-60, 0, 97, 470));
        long start = SystemClock.uptimeMillis();
        boolean[] there = {false};
        onTick = () -> {
            if (there[0] || SystemClock.uptimeMillis() - start < 600) return;
            shadowOf(left).setBoundsInScreen(new Rect(0, 0, 157, 470));
            there[0] = true;
        };
        long ms = finish(params(left.getId(), null));
        assertTrue("answered after " + ms + " ms, before the window was there", there[0]);

        onTick = null;
        shadowOf(left).setBoundsInScreen(new Rect(-60, 0, 97, 470));
        ms = finish(params(left.getId(), null));
        assertTrue("took " + ms + " ms", ms >= 1700);
        ms = finish(params(left.getId(), null));
        assertTrue("waited again for a window that stays there: " + ms + " ms", ms < SOON);
        long t0 = SystemClock.uptimeMillis();
        a.service.getTree(params(left.getId(), null));
        ms = SystemClock.uptimeMillis() - t0;
        assertFalse("took " + ms + " ms", ms > 250);
    }

    /** A pop-up that is partly off the screen at x, over an app that fills it or beside another one. */
    private AccessibilityWindowInfo popUp(int x, boolean overApp) {
        a = new A11y();
        PhoneAccessibilityService.instance = a.service;
        AccessibilityWindowInfo popUp = a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "PopUp", new Rect(x, 100, x + 160, 300),
                Node.of(LEFT, "android.widget.FrameLayout", x, 100, x + 160, 300)
                        .add(Node.of(LEFT, "android.widget.Button", x + 50, 150, x + 150, 200).click().text("PopUpItem")));
        a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Right", new Rect(overApp ? 0 : 163, 0, 320, 470), rightRoot);
        shadowOf(popUp).setActive(true);
        shadowOf(popUp).setFocused(true);
        shadowOf(a.service).setRootInActiveWindow(popUp.getRoot());
        return popUp;
    }

    private long read(Object window, String settle) throws Exception {
        long t0 = SystemClock.uptimeMillis();
        a.service.getTree(params(window, settle));
        return SystemClock.uptimeMillis() - t0;
    }

    @Test
    public void aPopUpLeftPastTheEdgeIsWaitedForOnce() throws Exception {
        for (boolean overApp : new boolean[] {true, false}) {
            for (boolean named : new boolean[] {false, true}) {
                AccessibilityWindowInfo popUp = popUp(-40, overApp);
                Object window = named ? popUp.getId() : null;
                String how = (overApp ? "over" : "beside") + " an app, " + (named ? "named" : "not named") + ": ";
                long first = read(window, null), next = read(window, null), other = read(named ? null : popUp.getId(), "fast");
                assertTrue(how + first + ", " + next + ", " + other + " ms", first >= 850 && next < 200 && other < 200);
                long t0 = SystemClock.uptimeMillis();
                a.service.finishAction(new JSONObject(), a.service.snapshot(), t0, params(window, null));
                long input = SystemClock.uptimeMillis() - t0;
                assertTrue(how + "an input took " + input + " ms", input < SOON);

                // Somewhere else it may be on its way again.
                shadowOf(popUp).setBoundsInScreen(new Rect(-80, 100, 80, 300));
                first = read(window, null);
                next = read(window, null);
                assertTrue(how + "moved " + first + ", " + next + " ms", first >= 850 && next < 200);
            }
        }
    }

    @Test
    public void aWindowThatCameBackIsWaitedForAgain() throws Exception {
        AccessibilityWindowInfo popUp = popUp(-40, true);
        long fast = read(null, "fast"), next = read(null, null);
        assertTrue(fast + ", " + next + " ms", fast >= 300 && next < 200);
        shadowOf(popUp).setBoundsInScreen(new Rect(0, 100, 160, 300));
        read(null, null);
        shadowOf(popUp).setBoundsInScreen(new Rect(-40, 100, 120, 300));
        next = read(null, null);
        assertTrue("took " + next + " ms", next >= 850);
    }

    @Test
    public void twoWindowsPastTheEdgeAreBothRemembered() throws Exception {
        // Each agent settles with its own half in view and the other one left out.
        shadowOf(left).setBoundsInScreen(new Rect(-60, 0, 97, 470));
        shadowOf(right).setBoundsInScreen(new Rect(163, 0, 380, 470));
        long[] ms = new long[6];
        for (int i = 0; i < ms.length; i++) ms[i] = read(i % 2 == 0 ? left.getId() : right.getId(), null);
        String took = java.util.Arrays.toString(ms);
        for (int i = 0; i < ms.length; i++) assertTrue(took, i < 2 ? ms[i] >= 850 : ms[i] < 200);
    }
}
