package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.robolectric.Shadows.shadowOf;

import android.accessibilityservice.AccessibilityService;
import android.content.ComponentName;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Rect;
import android.os.SystemClock;
import android.text.InputType;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.view.inputmethod.EditorInfo;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.RealObject;
import org.robolectric.shadows.ShadowAccessibilityNodeInfo;
import org.robolectric.shadows.ShadowAccessibilityService;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.util.ReflectionHelpers;

/**
 * Settle latency, structural stability under continuous content churn, settle
 * mode controls (normal / fast / none), open_url return_tree:false, and cursor
 * glide / recheckScreen invariants.
 */
@RunWith(RobolectricTestRunner.class)
public class SettleLatencyTest {
    private static final String APP = "com.example.live";
    private Thread ticker;
    private volatile boolean ticking;
    private volatile Runnable onTick;

    @Before
    public void freshInstall() {
        TestApp.reset();
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, "com.x8bit.bitwarden").commit();
        A11y.reset();
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5));
        onTick = null;
        // Keep ShadowSystemClock advancing 1:1 with wall time (matching a real
        // device) so Thread.sleep(ms) and SystemClock.uptimeMillis() agree.
        ticking = true;
        ticker = new Thread(() -> {
            long lastNs = System.nanoTime();
            while (ticking) {
                try {
                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    return;
                }
                long nowNs = System.nanoTime();
                long deltaMs = (nowNs - lastNs) / 1_000_000L;
                if (deltaMs > 0) {
                    lastNs += deltaMs * 1_000_000L;
                    ShadowSystemClock.advanceBy(Duration.ofMillis(deltaMs));
                }
                Runnable hook = onTick;
                if (hook != null) hook.run();
            }
        });
        ticker.setDaemon(true);
        ticker.start();
    }

    @After
    public void stopTicker() throws Exception {
        onTick = null;
        ticking = false;
        ticker.join(1000);
    }

    private static Node buttonScreen(String label, int top) {
        Node btn = Node.of(APP, "android.widget.Button", 20, top, 200, top + 60).click().text(label);
        return Node.of(APP, "android.widget.FrameLayout", 0, 0, 320, 470).add(btn);
    }

    private static AccessibilityEvent contentEvent() {
        AccessibilityEvent ev = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED);
        ev.setPackageName(APP);
        ev.setContentChangeTypes(AccessibilityEvent.CONTENT_CHANGE_TYPE_TEXT);
        return ev;
    }

    private static AccessibilityEvent paneAppearedEvent() {
        AccessibilityEvent ev = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED);
        ev.setPackageName(APP);
        ev.setContentChangeTypes(AccessibilityEvent.CONTENT_CHANGE_TYPE_PANE_APPEARED);
        return ev;
    }

    @Test
    public void continuousContentChurnExitsAtStructuralStabilityInsteadOfFullBudget() throws Exception {
        A11y a = new A11y();
        a.app("Live", buttonScreen("Start", 100));
        // Emit content-only updates every 25ms (like a timer/spinner/live feed).
        onTick = () -> a.service.onAccessibilityEvent(contentEvent());

        long t0 = SystemClock.uptimeMillis();
        JSONObject out = new JSONObject();
        a.service.finishAction(out, a.service.snapshot(), t0, new JSONObject());
        long normalElapsed = SystemClock.uptimeMillis() - t0;
        assertTrue("normal mode returns screen", out.has("screen"));
        assertTrue("normal mode under churn should exit well below 1.4s (was " + normalElapsed + "ms)",
                normalElapsed < 900);

        long t1 = SystemClock.uptimeMillis();
        JSONObject fastOut = new JSONObject();
        a.service.finishAction(fastOut, a.service.snapshot(), t1, new JSONObject("{\"settle\":\"fast\"}"));
        long fastElapsed = SystemClock.uptimeMillis() - t1;
        assertTrue("fast mode returns screen", fastOut.has("screen"));
        assertTrue("fast mode under churn should exit quickly (was " + fastElapsed + "ms)",
                fastElapsed < 500);
        assertTrue("fast mode (" + fastElapsed + "ms) should be faster than normal (" + normalElapsed + "ms)",
                fastElapsed < normalElapsed);

        long t2 = SystemClock.uptimeMillis();
        JSONObject noneOut = new JSONObject();
        a.service.finishAction(noneOut, a.service.snapshot(), t2, new JSONObject("{\"settle\":\"none\"}"));
        long noneElapsed = SystemClock.uptimeMillis() - t2;
        assertTrue("none mode returns screen", noneOut.has("screen"));
        assertTrue("none mode should not wait (was " + noneElapsed + "ms)", noneElapsed < 100);
    }

    @Test
    public void steadyScreenUnderContentChurnDoesNotStallTo1600ms() throws Exception {
        A11y a = new A11y();
        a.app("Live", buttonScreen("Timer 00:01", 100));
        onTick = () -> a.service.onAccessibilityEvent(contentEvent());
        // Ensure at least one content event is already recent.
        a.service.onAccessibilityEvent(contentEvent());

        long t0 = SystemClock.uptimeMillis();
        JSONObject normal = a.service.getTree(new JSONObject());
        long normalElapsed = SystemClock.uptimeMillis() - t0;
        assertTrue(normal.has("screen"));
        assertTrue("normal get_tree under content churn should not stall (was " + normalElapsed + "ms)",
                normalElapsed < 400);

        long t1 = SystemClock.uptimeMillis();
        JSONObject fast = a.service.getTree(new JSONObject("{\"settle\":\"fast\"}"));
        long fastElapsed = SystemClock.uptimeMillis() - t1;
        assertTrue(fast.has("screen"));
        assertTrue("fast get_tree ignores content-only churn (was " + fastElapsed + "ms)", fastElapsed < 100);

        long t2 = SystemClock.uptimeMillis();
        JSONObject none = a.service.getTree(new JSONObject("{\"settle\":\"none\"}"));
        long noneElapsed = SystemClock.uptimeMillis() - t2;
        assertTrue(none.has("screen"));
        assertTrue("none get_tree skips steadyScreen (was " + noneElapsed + "ms)", noneElapsed < 100);
    }

    @Test
    public void movingWindowAndPaneTransitionStillWaitUntilSettled() throws Exception {
        A11y a = new A11y();
        Node root = buttonScreen("Sheet", 100);
        // Start with the active window sliding in from off-screen (left = -40).
        AccessibilityWindowInfo win = a.window(
                AccessibilityWindowInfo.TYPE_APPLICATION, "Live", new Rect(-40, 0, 280, 470), root);
        shadowOf(win).setActive(true);
        shadowOf(win).setFocused(true);
        shadowOf(a.service).setRootInActiveWindow(root.info);

        long startAt = SystemClock.uptimeMillis();
        AtomicBoolean settled = new AtomicBoolean(false);
        onTick = () -> {
            if (!settled.get() && SystemClock.uptimeMillis() - startAt >= 300) {
                shadowOf(win).setBoundsInScreen(new Rect(0, 0, 320, 470));
                a.service.onAccessibilityEvent(paneAppearedEvent());
                settled.set(true);
            }
        };

        JSONObject out = new JSONObject();
        a.service.finishAction(out, a.service.snapshot(), startAt, new JSONObject());
        long elapsed = SystemClock.uptimeMillis() - startAt;
        assertTrue("must wait until window finishes sliding in", settled.get());
        assertTrue("must wait past pane appearance quiet window (was " + elapsed + "ms)", elapsed >= 450);
        assertTrue(out.has("screen"));
    }

    @Test
    public void returnTreeFalseWithExplicitSettleWaitsWithoutCapturingTree() throws Exception {
        A11y a = new A11y();
        Node btn = Node.of(APP, "android.widget.Button", 20, 100, 200, 160).click().text("Next");
        shadowOf(btn.info).setOnPerformActionListener((action, args) -> action == AccessibilityNodeInfo.ACTION_CLICK);
        a.app("Live", Node.of(APP, "android.widget.FrameLayout", 0, 0, 320, 470).add(btn));

        long t0 = SystemClock.uptimeMillis();
        JSONObject noSettle = a.service.click(new JSONObject("{\"text\":\"Next\",\"return_tree\":false}"));
        long noSettleMs = SystemClock.uptimeMillis() - t0;
        assertEquals(BridgeException.SENT, noSettle.getString("outcome"));
        assertFalse(noSettle.has("screen"));
        assertTrue("return_tree:false without settle returns immediately (was " + noSettleMs + "ms)",
                noSettleMs < 100);

        long t1 = SystemClock.uptimeMillis();
        JSONObject fastSettle = a.service.click(
                new JSONObject("{\"text\":\"Next\",\"return_tree\":false,\"settle\":\"fast\"}"));
        long fastSettleMs = SystemClock.uptimeMillis() - t1;
        assertEquals(BridgeException.SENT, fastSettle.getString("outcome"));
        assertFalse("explicit settle with return_tree:false still skips tree", fastSettle.has("screen"));
        assertTrue("explicit settle:fast waits at least quiet period (was " + fastSettleMs + "ms)",
                fastSettleMs >= 90);
        assertTrue("explicit settle:fast stays bounded (was " + fastSettleMs + "ms)", fastSettleMs < 500);
    }

    @Test
    public void openUrlWithReturnTreeFalseSkipsWaitForChange() throws Exception {
        // Register a browser handler for https:// so openUrl dispatches cleanly.
        ComponentName browser = new ComponentName("com.example.browser", "com.example.browser.Main");
        shadowOf(TestApp.app().getPackageManager()).addActivityIfNotPresent(browser);
        IntentFilter filter = new IntentFilter(Intent.ACTION_VIEW);
        filter.addCategory(Intent.CATEGORY_DEFAULT);
        filter.addCategory(Intent.CATEGORY_BROWSABLE);
        filter.addDataScheme("https");
        shadowOf(TestApp.app().getPackageManager()).addIntentFilterForActivity(browser, filter);

        A11y a = new A11y();
        a.app("Browser", Node.of("com.example.browser", "android.widget.FrameLayout", 0, 0, 320, 470));
        PhoneAccessibilityService.instance = a.service;
        RpcDispatcher rpc = new RpcDispatcher(TestApp.app());

        long t0 = SystemClock.uptimeMillis();
        JSONObject r = rpc.dispatch("open_url",
                new JSONObject("{\"url\":\"https://example.com\",\"return_tree\":false}"),
                t0 + 10_000, "test", 0);
        long elapsed = SystemClock.uptimeMillis() - t0;
        assertEquals(r.toString(), BridgeException.SENT, r.optString("outcome"));
        assertFalse(r.has("screen"));
        assertTrue("open_url return_tree:false must not block 2.5s in waitForChange (was " + elapsed + "ms)",
                elapsed < 200);

        long t1 = SystemClock.uptimeMillis();
        JSONObject none = rpc.dispatch("open_url",
                new JSONObject("{\"url\":\"https://example.com\",\"settle\":\"none\"}"),
                t1 + 10_000, "test", 0);
        long noneElapsed = SystemClock.uptimeMillis() - t1;
        assertEquals(none.toString(), BridgeException.SENT, none.optString("outcome"));
        assertTrue("open_url settle:none still returns tree", none.has("screen"));
        assertTrue("open_url settle:none must skip waitForChange (was " + noneElapsed + "ms)",
                noneElapsed < 200);
    }

    private static final String BROWSER = "com.example.browser";
    private static final String CHAT = "com.example.chat";

    /** A phone whose https links open in a browser, with a chat app next to it that opens chat: links. */
    private RpcDispatcher linkPhone(A11y a) throws Exception {
        ComponentName browser = new ComponentName(BROWSER, BROWSER + ".Main");
        shadowOf(TestApp.app().getPackageManager()).addActivityIfNotPresent(browser);
        IntentFilter view = new IntentFilter(Intent.ACTION_VIEW);
        view.addCategory(Intent.CATEGORY_DEFAULT);
        view.addCategory(Intent.CATEGORY_BROWSABLE);
        view.addDataScheme("https");
        shadowOf(TestApp.app().getPackageManager()).addIntentFilterForActivity(browser, view);
        ComponentName chat = new ComponentName(CHAT, CHAT + ".Main");
        shadowOf(TestApp.app().getPackageManager()).addActivityIfNotPresent(chat);
        IntentFilter main = new IntentFilter(Intent.ACTION_MAIN);
        main.addCategory(Intent.CATEGORY_LAUNCHER);
        shadowOf(TestApp.app().getPackageManager()).addIntentFilterForActivity(chat, main);
        IntentFilter own = new IntentFilter(Intent.ACTION_VIEW);
        own.addCategory(Intent.CATEGORY_DEFAULT);
        own.addCategory(Intent.CATEGORY_BROWSABLE);
        own.addDataScheme("chat");
        shadowOf(TestApp.app().getPackageManager()).addIntentFilterForActivity(chat, own);
        PhoneAccessibilityService.instance = a.service;
        return new RpcDispatcher(TestApp.app());
    }

    /** Puts pkg in a window of its own on the screen, or nothing at all, as between two apps. */
    private static void show(A11y a, String pkg) {
        a.clear();
        if (pkg == null) return;
        // A prompt is a dialog, everything else fills the screen.
        android.graphics.Rect r = PROMPT.equals(pkg) ? new android.graphics.Rect(30, 140, 290, 310) : new android.graphics.Rect(0, 0, 320, 470);
        Node page = Node.of(pkg, "android.widget.FrameLayout", r.left, r.top, r.right, r.bottom)
                .add(Node.of(pkg, "android.widget.TextView", r.left, r.top, r.right, r.top + 40).text("Page of " + pkg));
        shadowOf(a.app(pkg, page)).setBoundsInScreen(r);
    }

    /** From now on, shows each package once its time (ms from now) has come. */
    private void timeline(A11y a, Object... steps) {
        long start = SystemClock.uptimeMillis();
        AtomicInteger next = new AtomicInteger();
        onTick = () -> {
            int i = next.get();
            if (i >= steps.length || SystemClock.uptimeMillis() - start < (Integer) steps[i]) return;
            show(a, (String) steps[i + 1]);
            next.set(i + 2);
        };
    }

    private static JSONObject send(RpcDispatcher rpc, String action, String params, long budgetMs) throws Exception {
        return rpc.dispatch(action, new JSONObject(params), SystemClock.uptimeMillis() + budgetMs, "test", 0);
    }

    @Test
    public void openUrlWaitsPastTheBrowserForTheAppTheLinkEndsIn() throws Exception {
        A11y a = new A11y();
        RpcDispatcher rpc = linkPhone(a);
        String url = "\"url\":\"https://chat.example.com/room\"";

        show(a, APP);
        timeline(a, 150, BROWSER, 1800, CHAT);
        JSONObject plain = send(rpc, "open_url", "{" + url + "}", 15_000);
        assertEquals("without wait_package the browser is where it stops", BROWSER,
                plain.getJSONObject("screen").getString("package"));
        assertFalse(plain.has("launched"));

        show(a, APP);
        timeline(a, 150, BROWSER, 1800, CHAT);
        long t0 = SystemClock.uptimeMillis();
        JSONObject waited = send(rpc, "open_url", "{" + url + ",\"wait_package\":\"" + CHAT + "\"}", 15_000);
        long elapsed = SystemClock.uptimeMillis() - t0;
        assertTrue(waited.toString(), waited.getBoolean("launched"));
        assertEquals(CHAT, waited.getJSONObject("screen").getString("package"));
        assertTrue("ends soon after the app is there (was " + elapsed + "ms)", elapsed >= 1800 && elapsed < 3500);

        // The wait is the point of wait_package, so no tree and no settling leave it in place.
        show(a, APP);
        timeline(a, 150, BROWSER, 900, CHAT);
        JSONObject bare = send(rpc, "open_url",
                "{" + url + ",\"wait_package\":\"" + CHAT + "\",\"return_tree\":false,\"settle\":\"none\"}", 15_000);
        assertTrue(bare.toString(), bare.getBoolean("launched"));
        assertFalse(bare.has("screen"));
    }

    /** A browser with its bars, and below them a page, a file it shows itself, or nothing so far. */
    private static void showBrowser(A11y a, String page, String file) {
        a.clear();
        Node root = Node.of(BROWSER, "android.widget.FrameLayout", 0, 0, 320, 470)
                .add(Node.of(BROWSER, "android.widget.TextView", 0, 0, 320, 40).text("chat.example.com"));
        if (file != null) root.add(Node.of(BROWSER, "android.widget.TextView", 0, 60, 320, 100).text(file));
        if (page != null) {
            Node text = Node.of(BROWSER, "android.widget.TextView", 0, 60, 320, 100).text(page);
            if (!page.equals("Firefox")) text.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "staticText");
            root.add(Node.of(BROWSER, "android.webkit.WebView", 0, 40, 320, 470).add(text));
        }
        a.app("Browser", root);
    }

    /** A browser shows only its bars while a page loads. A link can also end in a question of the browser, or in a file. */
    @Test
    public void openUrlWaitsForThePageAndSaysWhatCameInstead() throws Exception {
        A11y a = new A11y();
        RpcDispatcher rpc = linkPhone(a);
        IntentFilter pages = new IntentFilter(Intent.ACTION_MAIN);
        pages.addCategory(Intent.CATEGORY_APP_BROWSER);
        shadowOf(TestApp.app().getPackageManager()).addIntentFilterForActivity(new ComponentName(BROWSER, BROWSER + ".Main"), pages);
        String link = "{\"url\":\"https://chat.example.com/room\"}";
        String[] comes = {"page", "question", "file", "", "at once", "page, after another", "another"};
        for (String what : comes) {
            show(a, APP);
            long start = SystemClock.uptimeMillis();
            AtomicInteger step = new AtomicInteger();
            onTick = () -> {
                long at = SystemClock.uptimeMillis() - start;
                if (at >= 150 && step.compareAndSet(0, 1)) showBrowser(a, what.equals("at once") ? "Firefox" : null, null);
                if (what.endsWith("another")) {
                    // A redirect: the first page goes before anybody has read it.
                    if (at >= 1000 && step.compareAndSet(1, 11)) showBrowser(a, "Moved", null);
                    if (at >= 1130 && step.compareAndSet(11, 1)) {
                        showBrowser(a, null, null);
                        step.set(what.startsWith("page") ? 12 : 13);
                    }
                    if (at >= 2500 && step.compareAndSet(12, 13)) showBrowser(a, "Welcome", null);
                    return;
                }
                if (at < 2500 || !step.compareAndSet(1, 2)) return;
                if (what.equals("page")) showBrowser(a, "Welcome", null);
                if (what.equals("file")) showBrowser(a, null, "Invoice.pdf");
                if (what.equals("question")) {
                    // The window in front comes first.
                    a.clear();
                    Node ask = Node.of(BROWSER, "android.widget.FrameLayout", 30, 140, 290, 310)
                            .add(Node.of(BROWSER, "android.widget.Button", 30, 140, 290, 200).text("Download file?").click());
                    shadowOf(a.app("Question", ask)).setBoundsInScreen(new android.graphics.Rect(30, 140, 290, 310));
                    shadowOf(a.service.getWindows().get(0)).setLayer(2);
                    AccessibilityWindowInfo below = a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Browser", new android.graphics.Rect(0, 0, 320, 470),
                            Node.of(BROWSER, "android.widget.FrameLayout", 0, 0, 320, 470));
                    shadowOf(below).setLayer(1);
                }
            };
            JSONObject r = send(rpc, "open_url", link, 15_000);
            long elapsed = SystemClock.uptimeMillis() - start;
            String tree = r.getJSONObject("screen").getString("tree"), hint = r.optString("hint");
            String shown = what.startsWith("page") ? "Welcome" : what.equals("file") ? "Invoice.pdf" : what.equals("question") ? "Download file?" : what.isEmpty() || what.equals("another") ? "chat.example.com" : "Firefox";
            // A slow machine has read the first page of the redirect while it was there.
            if (what.endsWith("another") && tree.contains("Moved")) continue;
            assertTrue(what + ": " + r, tree.contains(shown));
            // It cannot tell a file from bars, so it says what holds for both.
            boolean none = what.equals("file") || what.isEmpty() || what.equals("another");
            assertEquals(what + ": " + hint, none, hint.startsWith("No web page is on the screen so far."));
            boolean ends = what.startsWith("page") || what.equals("question"), once = what.equals("at once");
            assertTrue(what + " after " + elapsed, once ? elapsed < 2500 : elapsed >= 2500 && elapsed < (ends ? 5000 : 11_000));
            if (what.equals("question")) continue;
            // Nor does a wait take a page that never comes for one without that text.
            for (int ms : new int[] {0, 300}) {
                r = send(rpc, "wait", "{\"text\":\"Nowhere\",\"timeout_ms\":" + ms + "}", 15_000);
                assertEquals(what + ": " + r, ms > 0 && none, r.optString("hint").startsWith("The browser shows no web page so far."));
            }
        }
        onTick = null;
    }

    /** A link on a page opens the next one: that one is waited for while the browser shows that it loads, and nothing else is. */
    @Test
    public void aClickOnALinkWaitsForTheNextPage() throws Exception {
        A11y a = new A11y();
        RpcDispatcher rpc = linkPhone(a);
        IntentFilter pages = new IntentFilter(Intent.ACTION_MAIN);
        pages.addCategory(Intent.CATEGORY_APP_BROWSER);
        shadowOf(TestApp.app().getPackageManager()).addIntentFilterForActivity(new ComponentName(BROWSER, BROWSER + ".Main"), pages);
        for (String what : new String[] {"page", "late", "menu", "drawn", "beside", "beside, late", "goes later", "goes later, never"}) {
            // All in one window, as in the browser.
            Node root = Node.of(BROWSER, "android.widget.FrameLayout", 0, 0, 320, 470);
            java.util.function.Consumer<String> show = page -> {
                java.util.List<android.view.accessibility.AccessibilityNodeInfo> in = ReflectionHelpers.getField(shadowOf(root.info), "children");
                if (in != null) in.clear();
                root.add(Node.of(BROWSER, "android.widget.TextView", 0, 0, 320, 40).text("chat.example.com"));
                if (what.equals("drawn")) root.add(Node.of(BROWSER, "android.view.SurfaceView", 0, 0, 320, 470));
                if (page == null) return;
                Node text = Node.of(BROWSER, "android.widget.TextView", 0, 60, 320, 100).text(page);
                text.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "staticText");
                root.add(Node.of(BROWSER, "android.webkit.WebView", 0, 40, 320, 470).add(text));
            };
            show.accept("Welcome");
            boolean beside = what.startsWith("beside");
            if (beside) {
                // The other half of the screen has the focus, and keeps it.
                root.info.setBoundsInScreen(new Rect(0, 0, 158, 470));
                shadowOf(a.clear().app("Notes", Node.of("com.example.notes", "android.widget.FrameLayout", 162, 0, 320, 470)
                        .add(Node.of("com.example.notes", "android.widget.TextView", 170, 60, 310, 100).text("Milk")))).setBoundsInScreen(new Rect(162, 0, 320, 470));
                a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Browser", new Rect(0, 0, 158, 470), root);
            } else {
                a.clear().app("Browser", root);
            }
            String window = beside ? ",\"window\":\"" + BROWSER + "\"" : "";
            JSONObject before = send(rpc, "get_tree", beside ? "{" + window.substring(1) + "}" : "{}", 15_000);
            assertTrue(before.toString(), before.toString().contains("Welcome"));
            long[] tapped = {0};
            touches(a, new java.util.ArrayList<>(), () -> tapped[0] = SystemClock.uptimeMillis());
            AtomicInteger step = new AtomicInteger();
            long[] told = {0};
            onTick = () -> {
                long at = SystemClock.uptimeMillis() - tapped[0];
                if (tapped[0] == 0) return;
                boolean later = what.startsWith("goes");
                if (at >= (later ? 1000 : 200) && step.compareAndSet(0, 1)) {
                    show.accept(null);
                    if (!what.equals("menu") && !what.equals("drawn")) root.add(Node.of(BROWSER, "android.widget.ProgressBar", 0, 38, 320, 40).range(0, 100, 20));
                }
                if (at >= (later ? 3000 : 2500) && (what.equals("page") || what.equals("beside") || what.equals("goes later")) && step.compareAndSet(1, 2)) show.accept("Article");
                // The loading bar reports all the time.
                if (later && step.get() == 1 && at / 100 > told[0]) {
                    told[0] = at / 100;
                    a.service.onAccessibilityEvent(contentEventOf(root.info.getWindowId()));
                }
            };
            JSONObject r = send(rpc, "click", "{\"text\":\"Welcome\"" + window + "}", 15_000);
            long elapsed = SystemClock.uptimeMillis() - tapped[0];
            assertEquals(what + r, "sent", r.optString("outcome"));
            String tree = r.getJSONObject("screen").getString("tree");
            boolean comes = what.equals("page") || what.equals("beside") || what.equals("goes later"), noBar = what.equals("menu") || what.equals("drawn");
            assertEquals(what + r, comes, tree.contains("Article"));
            assertEquals(what + r, !comes && !what.equals("menu"), r.optString("hint").startsWith("The browser has not handed over"));
            assertTrue(what + " after " + elapsed, noBar ? elapsed < 2500 : elapsed >= 2500 && elapsed < 11_000);
            // Nor does the next look at it.
            if (what.equals("drawn")) assertTrue(send(rpc, "get_tree", "{}", 15_000).optString("hint").startsWith("The browser has not handed over"));
        }
        onTick = null;
    }

    /** A page asks its server first. Who gets the old tree with a "nothing changed", or without a word, clicks twice. */
    @Test
    @Config(shadows = Copies.class)
    public void aClickInAPageIsGivenTheTimeOfItsServer() throws Exception {
        Copies.all.clear();
        A11y a = new A11y();
        RpcDispatcher rpc = linkPhone(a);
        IntentFilter pages = new IntentFilter(Intent.ACTION_MAIN);
        pages.addCategory(Intent.CATEGORY_APP_BROWSER);
        shadowOf(TestApp.app().getPackageManager()).addIntentFilterForActivity(new ComponentName(BROWSER, BROWSER + ".Main"), pages);
        for (String what : new String[] {"late", "late, own bar", "late beside", "comes to front", "never", "dialog", "fast", "next page", "cursor", "loading", "loading on", "keyboard", "late keyboard",
                "typed before", "typed in vain", "stop button", "message", "was loading", "other field", "box, keyboard"}) {
            Node root = Node.of(BROWSER, "android.widget.FrameLayout", 0, 0, 320, 470);
            boolean fields = what.equals("cursor") || what.equals("other field");
            Node text = Node.of(BROWSER, fields ? "android.widget.EditText" : "android.widget.TextView", 0, 60, 320, 100).text("Issues");
            if (fields) text.edit().click();
            if (what.equals("cursor")) text.focus();
            if (what.startsWith("box")) text.check(false).click();
            text.info.getExtras().putInt(Copies.ID, 1);
            Copies.all.put(1, text);
            text.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", fields ? "textField" : "staticText");
            Node pulls = Node.of(BROWSER, "android.widget.TextView", 0, 160, 320, 200).text("Pulls");
            if (what.equals("other field")) pulls.edit().click().focus();
            pulls.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "staticText");
            Node page = Node.of(BROWSER, "android.webkit.WebView", 0, 40, 320, 470).add(text, pulls);
            Node reload = Node.of(BROWSER, "android.widget.ImageButton", 280, 0, 320, 40).desc("Reload").click();
            Node star = Node.of(BROWSER, "android.widget.ImageButton", 240, 0, 280, 40).desc("Bookmark").click();
            root.add(Node.of(BROWSER, "android.widget.TextView", 0, 0, 240, 40).text("code.example.com"), star, reload, page);
            Node progress = Node.of(BROWSER, "android.widget.ProgressBar", 0, 38, 320, 40).range(0, 100, 20);
            boolean loaded = what.equals("was loading") || what.equals("other field");
            if (loaded) root.add(progress);
            a.clear().app("Browser", root);
            AccessibilityWindowInfo browser = a.service.getWindows().get(0);
            int id = browser.getId();
            AtomicBoolean typing = new AtomicBoolean(what.endsWith("keyboard"));
            if (typing.get()) a.window(AccessibilityWindowInfo.TYPE_INPUT_METHOD, "Keyboard", new Rect(0, 300, 320, 470), null);
            String named = "";
            java.util.List<AccessibilityWindowInfo> after = new java.util.ArrayList<>();
            if (what.equals("late beside") || what.equals("comes to front")) {
                // The half that is touched comes first in the list, and gets the handle.
                named = ",\"window\":\"" + BROWSER + "\"";
                int left = what.equals("late beside") ? 320 : 200;
                AccessibilityWindowInfo half = a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Chat", new Rect(left, 0, left + 320, 470),
                        Node.of(CHAT, "android.widget.FrameLayout", left, 0, left + 320, 470).add(Node.of(CHAT, "android.widget.TextView", left, 200, left + 320, 240).text("Hi")));
                AccessibilityWindowInfo there = a.window(7, null, new Rect(440, 0, 520, 10), null), here = a.window(7, null, new Rect(120, 0, 180, 10), null);
                java.util.Collections.addAll(after, here, browser, half);
                shadowOf(a.service).setWindows(java.util.Arrays.asList(there, half, browser));
            }
            send(rpc, "get_tree", named.isEmpty() ? "{}" : "{" + named.substring(1) + "}", 15_000);
            long[] tapped = {0};
            if (what.startsWith("typed")) {
                // Who fills a form asks for no tree after each field.
                touches(a, new java.util.ArrayList<>(), () -> { });
                assertEquals("sent", send(rpc, "click", "{\"text\":\"Pulls\",\"return_tree\":false}", 15_000).optString("outcome"));
                if (what.equals("typed before")) pulls.text("Pulls of mine");
            }
            touches(a, new java.util.ArrayList<>(), () -> tapped[0] = SystemClock.uptimeMillis());
            AtomicInteger step = new AtomicInteger();
            boolean loads = what.startsWith("loading");
            Node line = Node.of(BROWSER, what.endsWith("own bar") || what.equals("never") ? "android.widget.TextView" : "android.view.View", 0, 40, 120, 43);
            line.info.getExtras().putInt(Copies.ID, 2);
            Copies.all.put(2, line);
            AtomicBoolean grown = new AtomicBoolean();
            AtomicInteger bar = new AtomicInteger();
            onTick = () -> {
                if (tapped[0] == 0) return;
                long at = SystemClock.uptimeMillis() - tapped[0];
                if (at >= (what.startsWith("late") ? 600 : 100) && typing.compareAndSet(true, false)) {
                    shadowOf(a.service).setWindows(java.util.Collections.singletonList(browser));
                    pulls.info.setBoundsInScreen(new Rect(0, 180, 320, 220));
                    a.service.onAccessibilityEvent(contentEventOf(id));
                }
                if (!after.isEmpty() && at >= 50 && bar.compareAndSet(0, 1)) {
                    shadowOf(a.service).setWindows(after);
                    a.service.onAccessibilityEvent(contentEventOf(id));
                }
                if (what.startsWith("box") && at >= 50 && bar.compareAndSet(0, 1)) {
                    text.check(true);
                    a.service.onAccessibilityEvent(contentEventOf(id));
                }
                if (loads && at >= 300 && bar.compareAndSet(0, 1)) {
                    root.add(progress);
                    a.service.onAccessibilityEvent(contentEventOf(id));
                }
                if (what.equals("stop button") && at >= 300 && bar.compareAndSet(0, 1)) {
                    reload.desc("Stop");
                    star.disable();
                    a.service.onAccessibilityEvent(contentEventOf(id));
                }
                if (what.equals("stop button") && at >= 900 && bar.compareAndSet(1, 2)) {
                    root.add(progress);
                    a.service.onAccessibilityEvent(contentEventOf(id));
                }
                if (what.equals("message") && at >= 700 && bar.compareAndSet(0, 1)) {
                    root.add(Node.of(BROWSER, "android.widget.TextView", 0, 430, 320, 470).text("Pop-up blocked"));
                    a.service.onAccessibilityEvent(contentEventOf(id));
                }
                if (what.equals("was loading") && at >= 400 && bar.compareAndSet(0, 1)) {
                    java.util.List<AccessibilityNodeInfo> in = ReflectionHelpers.getField(shadowOf(root.info), "children");
                    in.remove(in.size() - 1);
                    a.service.onAccessibilityEvent(contentEventOf(id));
                }
                if (what.equals("other field") && at >= 50 && bar.compareAndSet(0, 1)) {
                    pulls.info.setFocused(false);
                    text.focus();
                    a.service.onAccessibilityEvent(contentEventOf(id));
                }
                if (what.equals("loading") && at >= 3200 && bar.compareAndSet(1, 2)) {
                    text.text("Open 12");
                    a.service.onAccessibilityEvent(contentEventOf(id));
                }
                // A line at the top that says nothing in the tree: the page loads something. GitHub's gets longer.
                if (at >= 500 && step.compareAndSet(0, 1)) {
                    page.add(line);
                    a.service.onAccessibilityEvent(contentEventOf(id));
                }
                if (at >= 900 && line.info.getClassName().toString().endsWith("TextView") && grown.compareAndSet(false, true)) {
                    line.info.setBoundsInScreen(new Rect(0, 40, 200, 43));
                    a.service.onAccessibilityEvent(contentEventOf(id));
                }
                if (at < 1500 || !step.compareAndSet(1, 2)) return;
                if (what.startsWith("late") || what.equals("keyboard") || what.equals("typed before") || what.equals("stop button") || what.equals("was loading")) {
                    text.text("Open 12");
                    a.service.onAccessibilityEvent(contentEventOf(id));
                } else if (what.equals("dialog")) {
                    AccessibilityWindowInfo ask = a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Sign in", new Rect(30, 140, 290, 310),
                            Node.of(BROWSER, "android.widget.FrameLayout", 30, 140, 290, 310).add(Node.of(BROWSER, "android.widget.Button", 30, 140, 290, 200).text("Later").click()));
                    a.service.onAccessibilityEvent(contentEventOf(ask.getId()));
                    a.service.onAccessibilityEvent(contentEventOf(id));
                } else if (what.equals("next page")) {
                    // The old one goes, and only a second later there is the next one.
                    java.util.List<android.view.accessibility.AccessibilityNodeInfo> in = ReflectionHelpers.getField(shadowOf(page.info), "children");
                    in.clear();
                    a.service.onAccessibilityEvent(contentEventOf(id));
                }
            };
            Runnable first = onTick;
            if (what.equals("next page")) onTick = () -> {
                first.run();
                if (tapped[0] == 0 || SystemClock.uptimeMillis() - tapped[0] < 2700 || !step.compareAndSet(2, 3)) return;
                page.add(text.text("Open 12"));
                a.service.onAccessibilityEvent(contentEventOf(id));
            };
            JSONObject r = send(rpc, "click", "{\"text\":\"Issues\"" + named + (what.equals("fast") ? ",\"settle\":\"fast\"}"
                    : what.equals("loading on") ? ",\"return_screenshot\":true}" : "}"), 15_000);
            long elapsed = SystemClock.uptimeMillis() - tapped[0];
            assertEquals(what + r, "sent gesture_web", r.optString("outcome") + " " + r.optString("method"));
            boolean same = what.equals("never") || what.equals("cursor");
            boolean soon = what.equals("cursor") || what.equals("other field") || what.equals("message") || what.startsWith("box") || what.equals("comes to front"), vain = what.equals("never") || what.equals("typed in vain");
            assertEquals(what + r, !soon && !vain && !what.equals("dialog") && !what.equals("fast") && !what.equals("loading on"), r.getJSONObject("screen").toString().contains("Open 12"));
            assertEquals(what + r, same, r.optBoolean("tree_unchanged"));
            String hint = r.optString("hint");
            assertTrue(what + r, same || vain ? hint.startsWith("Nothing in the tree has changed so far") : what.equals("loading on") ? hint.startsWith("The page is the old one so far") : hint.isEmpty());
            assertTrue(what + " after " + elapsed, what.equals("loading") ? elapsed >= 3200 && elapsed < 5200 : what.equals("loading on") ? elapsed >= 5000 && elapsed < 8500
                    : soon ? elapsed < 2000 : what.equals("next page") ? elapsed >= 2700 && elapsed < 4700 : what.equals("fast") ? elapsed < 1000 : vain ? elapsed >= 2500 && elapsed < 6000 : elapsed >= 1500 && elapsed < 3500);
            if (!what.equals("never")) continue;
            // A game drawn on a page tells of nothing: only the first click takes that long.
            tapped[0] = 0;
            r = send(rpc, "click", "{\"text\":\"Issues\"}", 15_000);
            elapsed = SystemClock.uptimeMillis() - tapped[0];
            assertTrue(r + " after " + elapsed, r.optBoolean("tree_unchanged") && elapsed < 2000 && !r.has("hint"));
            // Beside it is another link.
            tapped[0] = 0;
            step.set(3);
            onTick = () -> {
                if (tapped[0] == 0 || SystemClock.uptimeMillis() - tapped[0] < 1500 || !step.compareAndSet(3, 4)) return;
                text.text("Open 12");
                a.service.onAccessibilityEvent(contentEventOf(id));
            };
            r = send(rpc, "click", "{\"text\":\"Pulls\"}", 15_000);
            assertTrue(r.toString(), r.getJSONObject("screen").toString().contains("Open 12") && !r.has("tree_unchanged"));
        }
        onTick = null;
    }

    /** So does what a search field finds. Whoever reads the old page types it once more. */
    @Test
    public void aSubmitInAPageIsGivenThatTimeToo() throws Exception {
        A11y a = new A11y();
        RpcDispatcher rpc = linkPhone(a);
        for (String what : new String[] {"results", "never", "app"}) {
            boolean web = !what.equals("app");
            Node root = Node.of(BROWSER, "android.widget.FrameLayout", 0, 0, 320, 470);
            Node field = Node.of(BROWSER, "android.widget.EditText", 0, 60, 320, 100).text("fold").edit().click().focus();
            Node text = Node.of(BROWSER, "android.widget.TextView", 0, 160, 320, 200).text("Nothing yet");
            for (Node n : new Node[] {field, text}) {
                if (web) n.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", n == field ? "searchBox" : "staticText");
            }
            field.info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER);
            long[] sent = {0};
            AtomicInteger step = new AtomicInteger();
            shadowOf(field.info).setOnPerformActionListener((action, args) -> {
                if (action == AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId()) sent[0] = SystemClock.uptimeMillis();
                return true;
            });
            root.add(web ? Node.of(BROWSER, "android.webkit.WebView", 0, 40, 320, 470).add(field, text) : field, web ? Node.of(BROWSER, "android.widget.TextView", 0, 0, 320, 40).text("wiki") : text);
            a.clear().app("Browser", root);
            int id = a.service.getWindows().get(0).getId();
            for (int turn = 0; turn < (what.equals("never") ? 2 : 1); turn++) {
                sent[0] = 0;
                onTick = () -> {
                    if (sent[0] == 0 || SystemClock.uptimeMillis() - sent[0] < 1500 || !what.equals("results") || !step.compareAndSet(0, 1)) return;
                    text.text("12 found");
                    a.service.onAccessibilityEvent(contentEventOf(id));
                };
                JSONObject r = send(rpc, "type", "{\"target\":{\"editable\":true},\"submit\":true}", 15_000);
                long elapsed = SystemClock.uptimeMillis() - sent[0];
                assertTrue(what + r, r.optBoolean("submit_sent"));
                assertEquals(what + r, "none_observed", r.optString("submit_effect"));
                assertEquals(what + r, what.equals("results"), r.getJSONObject("screen").toString().contains("12 found"));
                String hint = r.optString("hint");
                assertTrue(what + turn + r, !web ? hint.isEmpty() : what.equals("never") && turn == 0 ? hint.startsWith("Nothing in the tree has changed so far") : hint.startsWith("The field is still there"));
                assertTrue(what + turn + " after " + elapsed, what.equals("results") ? elapsed >= 1500 && elapsed < 3500
                        : what.equals("never") && turn == 0 ? elapsed >= 2500 && elapsed < 6000 : elapsed < 2000);
            }
        }
        onTick = null;
    }

    /** Around the submit the page and the keyboard do something of their own: that is not what came of it. */
    @Test
    @Config(shadows = Copies.class)
    public void whatComesWithASubmitIsNotWhatItWasFor() throws Exception {
        A11y a = new A11y();
        RpcDispatcher rpc = linkPhone(a);
        for (String what : new String[] {"bar", "keyboard comes", "suggestions close", "field cleared", "typed", "typed in vain", "refused", "enter", "enter in vain", "enter, new line"}) {
            Copies.all.clear();
            Copies.texts = true;
            Node root = Node.of(BROWSER, "android.widget.FrameLayout", 0, 0, 320, 470);
            Node field = Node.of(BROWSER, "android.widget.EditText", 0, 60, 320, 100).text("fold").inputType(android.text.InputType.TYPE_CLASS_TEXT).edit().click().focus();
            field.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "searchBox");
            field.info.getExtras().putInt(Copies.ID, 1);
            Copies.all.put(1, field);
            Node text = Node.of(BROWSER, "android.widget.TextView", 0, 160, 320, 200).text("Nothing yet");
            text.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "staticText");
            field.info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER);
            boolean closes = what.equals("suggestions close"), typed = what.startsWith("typed") || what.equals("refused"), enter = what.startsWith("enter");
            boolean vain = what.endsWith("in vain"), line = what.endsWith("new line"), soon = what.equals("refused") || what.equals("field cleared") || line;
            if (closes) field.state("Expanded");
            long[] sent = {0};
            shadowOf(field.info).setOnPerformActionListener((action, args) -> {
                if (action == AccessibilityNodeInfo.ACTION_SET_TEXT) {
                    field.text(args.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE).toString());
                }
                if (action != AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId()) return true;
                sent[0] = SystemClock.uptimeMillis();
                return !what.equals("refused");
            });
            // The bar stands before the field, as at the top of a page.
            Node page = Node.of(BROWSER, "android.webkit.WebView", 0, 40, 320, 470);
            if (enter) ReflectionHelpers.callInstanceMethod(root.info, "setSealed", ReflectionHelpers.ClassParameter.from(boolean.class, true));
            java.util.function.Consumer<Boolean> fill = bar -> {
                java.util.List<AccessibilityNodeInfo> in = ReflectionHelpers.getField(shadowOf(page.info), "children");
                if (in != null) in.clear();
                if (bar) page.add(Node.of(BROWSER, "android.widget.TextView", 0, 40, 120, 43));
                page.add(field, text);
            };
            fill.accept(false);
            a.clear().app("Browser", root.add(page));
            AccessibilityWindowInfo browser = a.service.getWindows().get(0);
            if (closes || enter) a.window(AccessibilityWindowInfo.TYPE_INPUT_METHOD, "Keyboard", new Rect(0, 300, 320, 470), null);
            android.view.inputmethod.EditorInfo editor = new android.view.inputmethod.EditorInfo();
            editor.packageName = BROWSER;
            editor.inputType = android.text.InputType.TYPE_CLASS_TEXT | (line ? android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0);
            if (line) field.info.setMultiLine(true);
            ReflectionHelpers.setField(a.service, "currentEditor", !enter ? null : new ImeEditor(editor, new ImeEditor.Connection() {
                public android.view.inputmethod.SurroundingText read(int limit) { return new android.view.inputmethod.SurroundingText("fold", 4, 4, 0); }
                public void selectAll() { }
                public void select(int start, int end) { }
                public void commit(String s) { }
                public void submit(int action) { }
                public void sendKey(android.view.KeyEvent event) {
                    sent[0] = SystemClock.uptimeMillis();
                    if (line) field.text("fold\n");
                }
            }));
            send(rpc, "get_tree", "{}", 15_000);
            for (int turn = 0; turn < (what.equals("enter in vain") ? 2 : 1); turn++) {
                sent[0] = 0;
                AtomicInteger step = new AtomicInteger();
                onTick = () -> {
                    long at = sent[0] == 0 ? -1 : SystemClock.uptimeMillis() - sent[0];
                    if (at >= 100 && step.compareAndSet(0, 1)) {
                        if (what.equals("bar")) fill.accept(true);
                        if (what.equals("field cleared")) field.text("");
                        if (what.equals("keyboard comes")) {
                            a.window(AccessibilityWindowInfo.TYPE_INPUT_METHOD, "Keyboard", new Rect(0, 300, 320, 470), null);
                            text.info.setBoundsInScreen(new Rect(0, 140, 320, 180));
                        }
                        if (closes) {
                            field.state(null);
                            shadowOf(a.service).setWindows(java.util.Collections.singletonList(browser));
                        }
                        a.service.onAccessibilityEvent(contentEventOf(browser.getId()));
                    }
                    if (at < 1500 || vain || soon || !step.compareAndSet(1, 2)) return;
                    text.text("12 found");
                    a.service.onAccessibilityEvent(contentEventOf(browser.getId()));
                };
                JSONObject r = enter ? send(rpc, "key", "{\"key\":\"enter\"}", 15_000)
                        : send(rpc, "type", "{\"target\":{\"editable\":true},\"submit\":true" + (typed ? ",\"text\":\"flip\"}" : "}"), 15_000);
                long elapsed = SystemClock.uptimeMillis() - sent[0];
                assertEquals(what + r, "sent", r.optString("outcome"));
                if (!enter) assertEquals(what + r, !what.equals("refused"), r.optBoolean("submit_sent"));
                assertEquals(what + r, !vain && !soon, r.getJSONObject("screen").toString().contains("12 found"));
                assertTrue(what + turn + " after " + elapsed, soon || turn == 1 ? elapsed < 2000 : vain ? elapsed >= 2500 && elapsed < 6000 : elapsed >= 1500 && elapsed < 3500);
                String hint = r.optString("hint");
                assertEquals(what + turn + r, enter && vain && turn == 0, hint.startsWith("Nothing in the tree has changed so far"));
                assertEquals(what + turn + r, enter && vain, r.optBoolean("tree_unchanged"));
                if (what.equals("typed in vain")) assertTrue(r.toString(), hint.startsWith("The field is still there"));
            }
        }
        Copies.texts = false;
        onTick = null;
    }

    /**
     * Samsung Internet shows from the start that the next page is on its way, by the button that stops it. The old page
     * closes or opens suggestions then, or empties itself, before it goes. A page that builds the next one itself has none.
     */
    @Test
    @Config(shadows = Copies.class)
    public void whatTheOldPageDoesUntilTheNextOneIsThereIsNotIt() throws Exception {
        A11y a = new A11y();
        RpcDispatcher rpc = linkPhone(a);
        IntentFilter pages = new IntentFilter(Intent.ACTION_MAIN);
        pages.addCategory(Intent.CATEGORY_APP_BROWSER);
        shadowOf(TestApp.app().getPackageManager()).addIntentFilterForActivity(new ComponentName(BROWSER, BROWSER + ".Main"), pages);
        for (String what : new String[] {"suggestions", "suggestions, quick", "suggestions, first page loads", "nothing, first page loads", "cleared, first page loads", "suggestions, bar comes back", "old page kept", "old page kept, keyboard goes last", "old page kept, first page loads", "emptied", "page goes", "other page, same title", "address typed", "dialog",
                "built in steps", "never named", "next field", "field stays",
                "click", "click, quick", "click, page goes", "click, frame loads", "click, clock", "click, message", "click, message, still loading",
                "tap", "tap, quick", "tap, page goes", "tap, frame loads", "tap, nothing loads", "tap, was loading", "tap, still loading", "tap, scrolled before", "tap, slow server", "tap, late change",
                "back", "back, page goes"}) {
            Copies.all.clear();
            Copies.texts = true;
            Copies.gone = false;
            boolean tap = what.startsWith("tap"), click = what.startsWith("click") || tap, back = what.startsWith("back"), message = what.contains("message");
            boolean loading = what.endsWith("still loading"), loaded = what.endsWith("was loading"), scrolled = what.endsWith("scrolled before"), slow = what.endsWith("slow server");
            // The browser keeps the old page for a back, and says of the field in it that it is there still.
            boolean kept = what.startsWith("old page kept"), last = what.endsWith("goes last"), bar = what.endsWith("bar comes back") || last, late = what.endsWith("late change");
            boolean steps = what.equals("built in steps") || what.equals("never named") || what.equals("next field");
            boolean stays = steps || loading || late || what.equals("field stays") || what.endsWith("nothing loads"), goes = what.endsWith("page goes");
            Node root = Node.of(BROWSER, "android.widget.FrameLayout", 0, 0, 320, 470);
            Node field = Node.of(BROWSER, "android.widget.EditText", 0, 60, 320, 100).text("fold").edit().click().focus();
            Node link = Node.of(BROWSER, "android.widget.TextView", 0, 160, 320, 200).text("Issues").click();
            Node[] parts = {field, link};
            for (int i = 0; i < parts.length; i++) {
                parts[i].info.getExtras().putString("AccessibilityNodeInfo.chromeRole", i == 0 ? "searchBox" : "link");
                parts[i].info.getExtras().putInt(Copies.ID, i + 1);
                Copies.all.put(i + 1, parts[i]);
            }
            field.info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER);
            Node page = Node.of(BROWSER, "android.webkit.WebView", 0, 40, 320, 470).text("Search").add(field, link);
            page.info.getExtras().putInt(Copies.ID, 10);
            Node reload = Node.of(BROWSER, "android.widget.ImageButton", 280, 0, 320, 40).desc("Reload").id("toolbar_reload").click();
            Node address = Node.of(BROWSER, "android.widget.EditText", 0, 0, 280, 40).text("code.example.com").id("location_bar_edit_text").edit().click();
            Node progress = Node.of(BROWSER, "android.widget.ProgressBar", 0, 38, 320, 40).range(0, 100, 20);
            // What says that the connection is safe is a button, but while a page loads a picture in the bar around it.
            Node safe = Node.of(BROWSER, "android.widget.ImageButton", 0, 0, 40, 40).desc("Secure connection").id("security_button").click();
            Node bars = Node.of(BROWSER, "android.widget.LinearLayout", 0, 0, 280, 40).id("url_bar_container").click().add(safe, address);
            root.add(bars, reload, page);
            boolean first = what.endsWith("first page loads");
            if (loading || loaded || first) reload.desc("Stop").id("toolbar_delete_url");
            if (first) safe.info.setClickable(false);
            a.clear().app("Browser", root);
            AccessibilityWindowInfo browser = a.service.getWindows().get(0);
            int id = browser.getId();
            // In half of the screen the browser has a second bar at the bottom, which makes room for the keyboard.
            if (bar) a.window(AccessibilityWindowInfo.TYPE_INPUT_METHOD, "Keyboard", new Rect(0, 300, 320, 470), null);
            send(rpc, "get_tree", "{}", 15_000);
            // Who works from pictures reads no tree again when the page is there, or stands elsewhere.
            if (loaded) reload.desc("Reload").id("toolbar_reload");
            if (scrolled || slow) {
                field.info.setBoundsInScreen(new Rect(0, 50, 320, 90));
                a.service.onAccessibilityEvent(contentEventOf(id));
            }
            long[] sent = {0};
            int went = shadowOf(a.service).getGlobalActionsPerformed().size();
            shadowOf(field.info).setOnPerformActionListener((action, args) -> {
                if (action == AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId()) sent[0] = SystemClock.uptimeMillis();
                return true;
            });
            touches(a, new java.util.ArrayList<>(), () -> sent[0] = SystemClock.uptimeMillis());
            java.util.function.Consumer<Node[]> shows = in -> {
                java.util.List<AccessibilityNodeInfo> now = ReflectionHelpers.getField(shadowOf(root.info), "children");
                now.clear();
                root.add(in);
                if (!kept) field.info.setVisibleToUser(false);
            };
            AtomicInteger step = new AtomicInteger();
            int changes = what.endsWith("clock") ? 3000 : what.endsWith("quick") ? 30 : late ? 420 : scrolled || slow ? 60_000 : 500, next = what.endsWith("clock") || scrolled ? 3800 : slow ? 60_000 : 1700;
            AtomicBoolean told = new AtomicBoolean(), closed = new AtomicBoolean();
            onTick = () -> {
                if (back && sent[0] == 0 && shadowOf(a.service).getGlobalActionsPerformed().size() > went) sent[0] = SystemClock.uptimeMillis();
                long at = sent[0] == 0 ? -1 : SystemClock.uptimeMillis() - sent[0];
                if (bar && at >= (last ? next : 100) && closed.compareAndSet(false, true)) {
                    shadowOf(a.service).setWindows(java.util.Collections.singletonList(browser));
                    for (int i = 0; i < 4; i++) root.add(Node.of(BROWSER, "android.widget.ImageButton", 80 * i, 430, 80 * i + 80, 470).desc("Tool " + i).click());
                } else if (at >= 350 && told.compareAndSet(false, true)) {
                    if (!stays) {
                        reload.desc("Stop").id("toolbar_delete_url");
                        safe.info.setClickable(false);
                    }
                    if (what.equals("address typed")) address.focus();
                } else if (at >= changes && step.compareAndSet(0, 2)) {
                    if (what.equals("emptied") || steps) field.info.setVisibleToUser(false);
                    if (what.equals("next field")) {
                        field.info.setFocused(false);
                        Node password = Node.of(BROWSER, "android.widget.EditText", 0, 210, 320, 250).hint("Password").edit().click().focus();
                        password.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "textField");
                        page.add(password);
                    }
                    if (what.equals("dialog")) {
                        a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Sign in", new Rect(30, 140, 290, 310),
                                Node.of(BROWSER, "android.widget.FrameLayout", 30, 140, 290, 310).add(Node.of(BROWSER, "android.widget.Button", 30, 140, 290, 200).text("Later").click()));
                    } else if (message) {
                        root.add(Node.of(BROWSER, "android.widget.TextView", 0, 430, 320, 470).text("Downloading"));
                    } else if (!what.startsWith("nothing")) {
                        if (what.startsWith("cleared")) field.text("");
                        link.text("Did you mean flip?");
                    }
                } else if (at >= 1200 && goes && step.compareAndSet(2, 3)) {
                    shows.accept(new Node[] {bars, progress});
                } else if (at >= next && !what.equals("never named") && !what.equals("next field") && !what.endsWith("frame loads") && step.getAndSet(4) < 4) {
                    Copies.gone = what.equals("old page kept, first page loads");
                    Node other = Node.of(BROWSER, "android.webkit.WebView", 0, 40, 320, 470).text(what.equals("other page, same title") ? "Search" : "12 results").add(link.text("12 found"));
                    other.info.getExtras().putInt(Copies.ID, steps ? 10 : 11);
                    // The next page is there and loads on.
                    if (!what.equals("other page, same title") && !Copies.gone) reload.desc("Reload").id("toolbar_reload");
                    safe.click();
                    shows.accept(new Node[] {bars, reload, other});
                } else {
                    return;
                }
                a.service.onAccessibilityEvent(contentEventOf(id));
            };
            JSONObject r = send(rpc, back ? "global_action" : click ? "click" : "type", back ? "{\"action\":\"back\"}" : tap ? "{\"x\":160,\"y\":180}" : click ? "{\"text\":\"Issues\"}" : "{\"target\":{\"text\":\"fold\"},\"submit\":true}", 15_000);
            long elapsed = SystemClock.uptimeMillis() - sent[0];
            onTick = null;
            assertEquals(what + r, "sent", r.optString("outcome"));
            String shown = r.getJSONObject("screen").toString(), hint = r.optString("hint");
            boolean soon = what.equals("address typed") || what.equals("dialog") || what.equals("next field") || what.startsWith("cleared") || message || stays && !steps, vain = what.equals("never named") || what.endsWith("frame loads");
            assertEquals(what + r, !soon && !vain && !slow, shown.contains("12 found"));
            if (late) assertTrue(what + r, shown.contains("Did you mean flip?"));
            assertTrue(what + " after " + elapsed, soon ? elapsed < 1700 : vain ? elapsed >= 2500 && elapsed < 4500 : slow ? elapsed >= 5000 && elapsed < 7500 : elapsed >= next && elapsed < next + 2000);
            assertEquals(what + r, what.endsWith("frame loads"), hint.startsWith("The page has changed, and the browser is still loading"));
            assertEquals(what + r, slow, hint.startsWith("The page is the old one so far"));
            if (!click && !back && !soon) assertEquals(what + r, "field_gone", r.optString("submit_effect"));
            if (!soon) assertFalse(what + r, hint.startsWith("The field is still there"));
        }
        Copies.texts = Copies.gone = false;
    }

    /** Who submits without a tree and asks for one next wants to see what came of it, and not the old page. */
    @Test
    @Config(shadows = Copies.class)
    public void theLookAfterASubmitIsOfTheNextPage() throws Exception {
        Copies.all.clear();
        for (String what : new String[] {"loads", "nothing loads", "slow server", "other input"}) {
            A11y a = new A11y();
            RpcDispatcher rpc = linkPhone(a);
            Node field = Node.of(BROWSER, "android.widget.EditText", 0, 60, 320, 100).text("fold").inputType(android.text.InputType.TYPE_CLASS_TEXT).edit().click().focus();
            field.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "searchBox");
            field.info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER);
            Node page = Node.of(BROWSER, "android.webkit.WebView", 0, 40, 320, 470).text("Search").add(field);
            page.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "rootWebArea");
            page.info.getExtras().putInt(Copies.ID, 10);
            field.info.getExtras().putInt(Copies.ID, 1);
            Node reload = Node.of(BROWSER, "android.widget.ImageButton", 280, 0, 320, 40).desc("Reload").id("toolbar_reload").click();
            Node root = Node.of(BROWSER, "android.widget.FrameLayout", 0, 0, 320, 470).add(reload, page);
            a.clear().app("Browser", root);
            int id = a.service.getWindows().get(0).getId();
            send(rpc, "get_tree", "{}", 15_000);
            long[] sent = {0};
            shadowOf(field.info).setOnPerformActionListener((action, args) -> {
                if (action == AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId()) sent[0] = SystemClock.uptimeMillis();
                return true;
            });
            AtomicInteger step = new AtomicInteger();
            onTick = () -> {
                long at = sent[0] == 0 ? -1 : SystemClock.uptimeMillis() - sent[0];
                if (at >= 350 && !what.equals("nothing loads") && step.compareAndSet(0, 1)) {
                    reload.desc("Stop").id("toolbar_delete_url");
                } else if (at >= 1900 && !what.equals("slow server") && step.compareAndSet(1, 2)) {
                    Node results = Node.of(BROWSER, "android.webkit.WebView", 0, 40, 320, 470).text("12 results").add(Node.of(BROWSER, "android.widget.TextView", 0, 160, 320, 200).text("12 found"));
                    results.info.getExtras().putInt(Copies.ID, 11);
                    java.util.List<AccessibilityNodeInfo> now = ReflectionHelpers.getField(shadowOf(root.info), "children");
                    now.clear();
                    root.add(reload.desc("Reload").id("toolbar_reload"), results);
                } else return;
                a.service.onAccessibilityEvent(contentEventOf(id));
            };
            JSONObject r = send(rpc, "type", "{\"target\":{\"text\":\"fold\"},\"submit\":true,\"return_tree\":false}", 15_000);
            assertTrue(what + r, r.optBoolean("submit_sent"));
            long took = SystemClock.uptimeMillis() - sent[0];
            assertTrue(what + " took " + took, took < 1700);
            // What the client does next has its own answer.
            if (what.equals("other input")) assertEquals("sent", send(rpc, "global_action", "{\"action\":\"back\",\"return_tree\":false}", 15_000).optString("outcome"));
            long asked = SystemClock.uptimeMillis();
            r = send(rpc, "get_tree", "{\"_direct\":true}", 15_000);
            long after = SystemClock.uptimeMillis() - sent[0], waited = SystemClock.uptimeMillis() - asked;
            assertEquals(what + r + " after " + after, what.equals("loads"), r.getJSONObject("screen").getString("tree").contains("12 found"));
            assertEquals(what + r, what.equals("slow server"), r.optString("hint").startsWith("The page is the old one so far"));
            if (what.equals("nothing loads") || what.equals("other input")) assertTrue(what + " waited " + waited, waited < 900);
            if (what.equals("slow server")) assertTrue(what + " after " + after, after >= 2500 && after < 4500);
            onTick = null;
        }
    }

    /** The page before takes as long. The next back would leave that one as well. */
    @Test
    public void aBackInABrowserIsGivenThatTimeToo() throws Exception {
        A11y a = new A11y();
        RpcDispatcher rpc = linkPhone(a);
        IntentFilter pages = new IntentFilter(Intent.ACTION_MAIN);
        pages.addCategory(Intent.CATEGORY_APP_BROWSER);
        shadowOf(TestApp.app().getPackageManager()).addIntentFilterForActivity(new ComponentName(BROWSER, BROWSER + ".Main"), pages);
        for (String what : new String[] {"page", "never", "search bar", "tabs", "other app"}) {
            String app = what.equals("other app") ? CHAT : BROWSER;
            Node root = Node.of(app, "android.widget.FrameLayout", 0, 0, 320, 470);
            Node text = Node.of(app, "android.widget.TextView", 0, 60, 320, 100).text("Issues");
            text.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "staticText");
            Node next = Node.of(app, "android.widget.ImageButton", 280, 0, 320, 40).desc("Forward").click().disable();
            Node find = Node.of(app, "android.widget.TextView", 0, 430, 320, 470).text("Find in page");
            root.add(next, what.equals("tabs") ? text : Node.of(app, "android.webkit.WebView", 0, 40, 320, 430).add(text), find);
            a.clear().app("Browser", root);
            int id = a.service.getWindows().get(0).getId();
            send(rpc, "get_tree", "{}", 15_000);
            for (int turn = 0; turn < (what.equals("never") ? 2 : 1); turn++) {
                int went = shadowOf(a.service).getGlobalActionsPerformed().size();
                long[] at = {0};
                AtomicInteger step = new AtomicInteger();
                onTick = () -> {
                    if (at[0] == 0 && shadowOf(a.service).getGlobalActionsPerformed().size() > went) at[0] = SystemClock.uptimeMillis();
                    long since = at[0] == 0 ? -1 : SystemClock.uptimeMillis() - at[0];
                    if (since >= 50 && step.compareAndSet(0, 1)) {
                        if (what.equals("page")) next.info.setEnabled(true);
                        if (what.equals("search bar")) {
                            java.util.List<AccessibilityNodeInfo> in = ReflectionHelpers.getField(shadowOf(root.info), "children");
                            in.remove(in.size() - 1);
                        }
                        a.service.onAccessibilityEvent(contentEventOf(id));
                    }
                    if (since >= 1500 && what.equals("page") && step.compareAndSet(1, 2)) {
                        text.text("Open 12");
                        a.service.onAccessibilityEvent(contentEventOf(id));
                    }
                };
                JSONObject r = send(rpc, "global_action", "{\"action\":\"back\"}", 15_000);
                long elapsed = SystemClock.uptimeMillis() - at[0];
                assertEquals(what + r, "sent", r.optString("outcome"));
                assertEquals(what + r, what.equals("page"), r.getJSONObject("screen").toString().contains("Open 12"));
                boolean same = !what.equals("page") && !what.equals("search bar");
                assertEquals(what + r, same, r.optBoolean("tree_unchanged"));
                assertEquals(what + turn + r, same && turn == 0, r.optString("hint").startsWith("Nothing in the tree has changed"));
                assertTrue(what + turn + " after " + elapsed, what.equals("page") ? elapsed >= 1500 && elapsed < 3500
                        : what.equals("never") && turn == 0 ? elapsed >= 2500 && elapsed < 6000 : elapsed < 2000);
            }
        }
        onTick = null;
    }

    @Test
    public void openUrlFromTheAppItselfWaitsUntilTheBrowserIsGoneAgain() throws Exception {
        A11y a = new A11y();
        RpcDispatcher rpc = linkPhone(a);
        String link = "{\"url\":\"https://chat.example.com/room\",\"wait_package\":\"" + CHAT + "\"";
        for (String rest : new String[] {"}", ",\"return_tree\":false}", ",\"settle\":\"none\"}"}) {
            show(a, CHAT);
            // Between two apps no app window is listed for a moment.
            timeline(a, 100, null, 400, BROWSER, 1200, null, 1300, CHAT);
            long t0 = SystemClock.uptimeMillis();
            JSONObject r = send(rpc, "open_url", link + rest, 15_000);
            long elapsed = SystemClock.uptimeMillis() - t0;
            assertTrue(r.toString(), r.getBoolean("launched"));
            if (r.has("screen")) assertEquals(CHAT, r.getJSONObject("screen").getString("package"));
            assertTrue(rest + " must not take the app it started from for the answer (was " + elapsed + "ms)",
                    elapsed >= 1300);
        }
    }

    @Test
    public void openUrlFromTheAppItselfWaitsForASlowBrowser() throws Exception {
        A11y a = new A11y();
        RpcDispatcher rpc = linkPhone(a);
        String link = "{\"url\":\"https://chat.example.com/room\",\"wait_package\":\"" + CHAT + "\"";
        Object[][] slow = {
            // Nothing is listed until the browser is there at last.
            {100, null, 2600, BROWSER, 4000, CHAT},
            // The app stays in front for as long as the browser needs to start.
            {3000, BROWSER, 4000, CHAT},
        };
        for (Object[] steps : slow) {
            for (String rest : new String[] {"}", ",\"return_tree\":false}"}) {
                show(a, CHAT);
                timeline(a, steps);
                long t0 = SystemClock.uptimeMillis();
                JSONObject r = send(rpc, "open_url", link + rest, 15_000);
                long elapsed = SystemClock.uptimeMillis() - t0;
                assertTrue(r.toString(), r.getBoolean("launched"));
                if (r.has("screen")) assertEquals(CHAT, r.getJSONObject("screen").getString("package"));
                assertTrue("answered after " + elapsed + "ms", elapsed >= 4000);
            }
        }

        // The browser never showed up, so the link never got to the app.
        show(a, CHAT);
        onTick = null;
        JSONObject r = send(rpc, "open_url", link + ",\"timeout_ms\":600}", 15_000);
        assertFalse(r.toString(), r.getBoolean("launched"));
    }

    @Test
    public void openUrlFromTheAppItselfNoticesABrowserItNeverSaw() throws Exception {
        A11y a = new A11y();
        RpcDispatcher rpc = linkPhone(a);
        show(a, CHAT);
        timeline(a, 100, null, 400, CHAT);
        long t0 = SystemClock.uptimeMillis();
        JSONObject r = send(rpc, "open_url", "{\"url\":\"https://chat.example.com/room\",\"wait_package\":\""
                + CHAT + "\",\"return_tree\":false}", 15_000);
        long elapsed = SystemClock.uptimeMillis() - t0;
        assertTrue(r.toString(), r.getBoolean("launched"));
        assertTrue("took " + elapsed + "ms", elapsed >= 1100 && elapsed < 1900);
    }

    @Test
    public void openUrlWaitsAgainWhenTheAppIsCoveredWhileItSettles() throws Exception {
        A11y a = new A11y();
        RpcDispatcher rpc = linkPhone(a);
        show(a, APP);
        timeline(a, 150, BROWSER, 600, CHAT, 700, BROWSER, 2000, CHAT);
        JSONObject r = send(rpc, "open_url", "{\"url\":\"https://chat.example.com/room\",\"wait_package\":\""
                + CHAT + "\"}", 15_000);
        assertTrue(r.toString(), r.getBoolean("launched"));
        assertEquals(CHAT, r.getJSONObject("screen").getString("package"));

        // It is still covered when the time is up: launched goes with the screen.
        show(a, APP);
        timeline(a, 150, BROWSER, 600, CHAT, 700, BROWSER);
        r = send(rpc, "open_url", "{\"url\":\"https://chat.example.com/room\",\"wait_package\":\""
                + CHAT + "\",\"timeout_ms\":1500}", 15_000);
        assertFalse(r.toString(), r.getBoolean("launched"));
        assertEquals(BROWSER, r.getJSONObject("screen").getString("package"));
    }

    @Test
    public void aShortScriptStillWaitsForTheApp() throws Exception {
        A11y a = new A11y();
        RpcDispatcher rpc = linkPhone(a);
        String link = "{\"url\":\"https://chat.example.com/room\",\"wait_package\":\"" + CHAT + "\"";
        String[][] calls = {
            {"open_app", "{\"app\":\"" + CHAT + "\",\"return_tree\":false}"},
            {"open_app", "{\"app\":\"" + CHAT + "\"}"},
            {"open_url", link + ",\"return_tree\":false}"},
            {"open_url", link + "}"},
        };
        for (String[] call : calls) {
            show(a, APP);
            timeline(a, 300, CHAT);
            long t0 = SystemClock.uptimeMillis();
            JSONObject r = send(rpc, call[0], call[1], 3000);
            long elapsed = SystemClock.uptimeMillis() - t0;
            assertTrue(call[1] + ": " + r, r.getBoolean("launched"));
            assertTrue(call[1] + " took " + elapsed + "ms", elapsed >= 300 && elapsed < 2000);
        }
    }

    @Test
    public void openUrlFromTheAppItselfEndsSoonWhenTheAppHandlesTheLink() throws Exception {
        A11y a = new A11y();
        RpcDispatcher rpc = linkPhone(a);
        String params = "{\"url\":\"chat://room\",\"allow_deep_link\":true,\"wait_package\":\"" + CHAT
                + "\",\"return_tree\":false}";
        show(a, CHAT);
        // The first call of a run takes longer than the app does here.
        send(rpc, "open_url", params.replace("}", ",\"timeout_ms\":300}"), 15_000);
        timeline(a, 150, CHAT);
        long t0 = SystemClock.uptimeMillis();
        JSONObject moved = send(rpc, "open_url", params, 15_000);
        long elapsed = SystemClock.uptimeMillis() - t0;
        assertTrue(moved.toString(), moved.getBoolean("launched"));
        assertTrue("another screen of the same app (was " + elapsed + "ms)", elapsed >= 150 && elapsed < 900);

        onTick = null;
        t0 = SystemClock.uptimeMillis();
        JSONObject still = send(rpc, "open_url", params, 15_000);
        elapsed = SystemClock.uptimeMillis() - t0;
        assertTrue(still.toString(), still.getBoolean("launched"));
        assertTrue("the very same screen (was " + elapsed + "ms)", elapsed >= 2400 && elapsed < 3000);
    }

    @Test
    public void openWaitsEndOnTimeoutAndBeforeTheDeadline() throws Exception {
        A11y a = new A11y();
        RpcDispatcher rpc = linkPhone(a);
        show(a, APP);
        String link = "{\"url\":\"https://chat.example.com/room\",\"wait_package\":\"" + CHAT + "\"";
        String[][] calls = {
            {"open_url", link + ",\"timeout_ms\":300,\"settle\":\"none\"}", "15000", "300"},
            {"open_app", "{\"app\":\"" + CHAT + "\",\"timeout_ms\":300,\"settle\":\"none\"}", "15000", "300"},
            // Little is left of the script this step runs in: reading the screen needs some of it.
            {"open_url", link + ",\"settle\":\"none\"}", "2400", "1200"},
            {"open_app", "{\"app\":\"" + CHAT + "\",\"settle\":\"none\"}", "2400", "1200"},
            {"open_app", "{\"app\":\"" + CHAT + "\",\"settle\":\"none\"}", "3600", "2100"},
        };
        for (String[] call : calls) {
            long t0 = SystemClock.uptimeMillis();
            JSONObject r = send(rpc, call[0], call[1], Long.parseLong(call[2]));
            long elapsed = SystemClock.uptimeMillis() - t0;
            assertEquals(call[1] + ": " + r, BridgeException.SENT, r.optString("outcome"));
            assertFalse(call[1], r.getBoolean("launched"));
            assertEquals(APP, r.getJSONObject("screen").getString("package"));
            long wait = Long.parseLong(call[3]);
            assertTrue(call[1] + " took " + elapsed + "ms", elapsed >= wait - 50 && elapsed < wait + 600);
        }
    }

    private static final String PROMPT = "com.google.android.permissioncontroller";

    /** As {@link #timeline}, but counted from the moment the call starts the app, however long it takes to get there. */
    private void onceStarted(A11y a, Object... steps) {
        while (shadowOf(TestApp.app()).getNextStartedActivity() != null) { }
        onTick = () -> {
            if (shadowOf(TestApp.app()).peekNextStartedActivity() != null) timeline(a, steps);
        };
    }

    @Test
    public void openAppDoesNotWaitForAnAppBehindAPermissionPrompt() throws Exception {
        A11y a = new A11y();
        RpcDispatcher rpc = linkPhone(a);
        show(a, APP);
        onceStarted(a, 100, null, 300, PROMPT);
        long t0 = SystemClock.uptimeMillis();
        JSONObject r = send(rpc, "open_app", "{\"app\":\"" + CHAT + "\",\"return_tree\":false}", 15_000);
        long elapsed = SystemClock.uptimeMillis() - t0;
        assertFalse(r.toString(), r.getBoolean("launched"));
        assertEquals(r.toString(), PROMPT, r.getString("in_front"));
        assertTrue("took " + elapsed + "ms", elapsed >= 300 && elapsed < 2200);

        // The question was there before the start, so it is no answer to it: the app comes up over it.
        show(a, PROMPT);
        onceStarted(a, 900, CHAT);
        r = send(rpc, "open_app", "{\"app\":\"" + CHAT + "\",\"return_tree\":false}", 15_000);
        assertTrue(r.toString(), r.getBoolean("launched"));
        assertFalse(r.toString(), r.has("in_front"));
    }

    /** A prompt for a permission is the opened app's, and that covers the protected one from before. Which app to open it with is asked over that one. */
    @Test
    public void onlyAPromptOfTheOpenedAppIsNotOverTheProtectedOneFromBefore() throws Exception {
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, APP).commit();
        A11y a = new A11y();
        RpcDispatcher rpc = linkPhone(a);
        for (String asks : new String[] {PROMPT, "android"}) {
            show(a, APP);
            assertEquals("blocked_app", send(rpc, "get_tree", "{}", 15_000).optString("error_code"));
            onceStarted(a, 100, null, 300, asks);
            JSONObject r = send(rpc, "open_app", "{\"app\":\"" + CHAT + "\",\"return_tree\":false}", 15_000);
            assertEquals(r.toString(), asks, r.getString("in_front"));
            onTick = null;
            for (int i = 0; i < 2; i++) {
                assertEquals(asks, asks.equals(PROMPT) ? "" : "blocked_app", send(rpc, "get_tree", "{}", 15_000).optString("error_code"));
            }
        }
    }

    @Test
    public void openAppStopsWaitingOnceAnotherAppStaysInFront() throws Exception {
        A11y a = new A11y();
        RpcDispatcher rpc = linkPhone(a);
        String open = "{\"app\":\"" + CHAT + "\",\"return_tree\":false}";
        // The app was left on a page that belongs to another package, and that page is what comes up.
        Object[][] steps = {{}, {200, null, 300, BROWSER}};
        for (Object[] s : steps) {
            show(a, s.length == 0 ? BROWSER : APP);
            onceStarted(a, s);
            long t0 = SystemClock.uptimeMillis();
            JSONObject r = send(rpc, "open_app", open, 15_000);
            long elapsed = SystemClock.uptimeMillis() - t0;
            assertFalse(r.toString(), r.getBoolean("launched"));
            assertEquals(r.toString(), BROWSER, r.getString("in_front"));
            assertTrue("took " + elapsed + "ms", elapsed >= 2400 && elapsed < 4000);
        }

        // An app that signs in through another one first still counts as opened.
        show(a, APP);
        onceStarted(a, 200, BROWSER, 2200, CHAT);
        assertTrue(send(rpc, "open_app", open, 15_000).getBoolean("launched"));

        // The home screen stays for as long as a slow app needs.
        ComponentName home = new ComponentName(APP, APP + ".Home");
        shadowOf(TestApp.app().getPackageManager()).addActivityIfNotPresent(home);
        IntentFilter main = new IntentFilter(Intent.ACTION_MAIN);
        main.addCategory(Intent.CATEGORY_HOME);
        main.addCategory(Intent.CATEGORY_DEFAULT);
        shadowOf(TestApp.app().getPackageManager()).addIntentFilterForActivity(home, main);
        show(a, APP);
        onceStarted(a, 3500, CHAT);
        assertTrue(send(rpc, "open_app", open, 15_000).getBoolean("launched"));
    }

    @Test
    public void openUrlRefusesAWaitItCannotKeepBeforeOpeningTheLink() throws Exception {
        A11y a = new A11y();
        RpcDispatcher rpc = linkPhone(a);
        show(a, APP);
        String[][] refused = {
            {"\"wait_package\":\"  \"", "invalid_args"},
            {"\"timeout_ms\":500", "invalid_args"},
            {"\"wait_package\":\"" + CHAT + "\",\"timeout_ms\":null", "invalid_args"},
            {"\"wait_package\":\"" + CHAT + "\",\"timeout_ms\":10001", "invalid_args"},
            {"\"return_tree\":\"false\"", "invalid_args"},
            {"\"wait_package\":\"" + CHAT + "\",\"timeout_ms\":\"soon\"", "invalid_args"},
            {"\"wait_package\":\"com.example.missing\"", "app_not_found"},
            // Installed, but nothing phone_list_apps would show: the answer must not tell them apart.
            {"\"wait_package\":\"" + BROWSER + "\"", "app_not_found"},
            {"\"wait_package\":\"com.x8bit.bitwarden\"", "blocked_app"},
        };
        for (String[] c : refused) {
            JSONObject r = send(rpc, "open_url", "{\"url\":\"https://chat.example.com/room\"," + c[0] + "}", 15_000);
            assertEquals(c[0] + ": " + r, c[1], r.optString("error_code"));
            assertEquals(c[0] + ": " + r, BridgeException.NOT_SENT, r.optString("outcome"));
        }
        assertEquals("nothing was opened", null, shadowOf(TestApp.app()).getNextStartedActivity());
    }

    @Test
    public void scrollAlreadyFoundSkipsRedundantSettle() throws Exception {
        A11y a = new A11y();
        Node list = Node.of(APP, "android.widget.RecyclerView", 0, 0, 320, 470).scroll();
        list.add(Node.of(APP, "android.widget.TextView", 10, 40, 200, 80).text("Already Here"));
        a.app("Live", Node.of(APP, "android.widget.FrameLayout", 0, 0, 320, 470).add(list));

        // The first call of a run takes longer.
        a.service.scroll(new JSONObject("{\"until_text\":\"Already Here\"}"), SystemClock.uptimeMillis() + 10_000);
        long t0 = SystemClock.uptimeMillis();
        JSONObject r = a.service.scroll(
                new JSONObject("{\"until_text\":\"Already Here\"}"), t0 + 10_000);
        long elapsed = SystemClock.uptimeMillis() - t0;
        assertEquals(0, r.getInt("scrolls"));
        assertEquals("nothing was scrolled", BridgeException.NOT_SENT, r.getString("outcome"));
        assertFalse(r.toString(), r.has("error_code"));
        assertTrue(r.getBoolean("found"));
        assertTrue(r.has("screen"));
        assertTrue("scroll with 0 scrolls should not pay settle wait (was " + elapsed + "ms)", elapsed < 100);
    }

    @Test
    public void invalidSettleRejectedBeforeSideEffect() throws Exception {
        A11y a = new A11y();
        AtomicInteger clicks = new AtomicInteger();
        Node btn = Node.of(APP, "android.widget.Button", 20, 100, 200, 160).click().text("Go");
        shadowOf(btn.info).setOnPerformActionListener((action, args) -> {
            clicks.incrementAndGet();
            return true;
        });
        a.app("Live", Node.of(APP, "android.widget.FrameLayout", 0, 0, 320, 470).add(btn));
        PhoneAccessibilityService.instance = a.service;
        RpcDispatcher rpc = new RpcDispatcher(TestApp.app());

        for (String action : new String[] {"click", "type", "scroll", "global_action", "open_app", "open_url", "read_list"}) {
            JSONObject p = new JSONObject().put("settle", "turbo");
            if ("click".equals(action)) p.put("text", "Go");
            if ("type".equals(action)) p.put("text", "hi");
            if ("global_action".equals(action)) p.put("action", "back");
            if ("open_app".equals(action)) p.put("app", "Shop");
            if ("open_url".equals(action)) p.put("url", "https://example.com");
            JSONObject r = rpc.dispatch(action, p, SystemClock.uptimeMillis() + 5000, "test", 0);
            assertEquals(action + ": " + r, "invalid_args", r.optString("error_code"));
            assertEquals(action + ": " + r, BridgeException.NOT_SENT, r.optString("outcome"));
        }
        assertEquals("invalid settle must never send the click", 0, clicks.get());

        for (String action : new String[] {"get_tree", "find", "wait"}) {
            JSONObject p = new JSONObject().put("settle", 42);
            if ("find".equals(action) || "wait".equals(action)) p.put("text", "Go");
            JSONObject r = rpc.dispatch(action, p, SystemClock.uptimeMillis() + 5000, "test", 0);
            assertEquals(action + ": " + r, "invalid_args", r.optString("error_code"));
        }
    }

    @Test
    public void glideDurationCurveSnapsShortMovesAndStaysBelowCap() {
        assertEquals(0L, AgentOverlay.glideDurationMs(0f));
        assertEquals(0L, AgentOverlay.glideDurationMs(11.9f));
        assertEquals(65L, AgentOverlay.glideDurationMs(12f));
        assertEquals(65L, AgentOverlay.glideDurationMs(80f));
        long mid = AgentOverlay.glideDurationMs(300f);
        assertTrue("mid-distance glide should be ~98ms, got " + mid, mid >= 90L && mid <= 110L);
        assertEquals(175L, AgentOverlay.glideDurationMs(2000f));
        assertTrue("GLIDE_CAP_MS must stay within 300ms UI promise", AgentOverlay.GLIDE_CAP_MS <= 300L);
        assertTrue("max glide must stay within GLIDE_CAP_MS",
                AgentOverlay.glideDurationMs(5000f) <= AgentOverlay.GLIDE_CAP_MS);
    }

    @Test
    public void clickRechecksPauseAndGuardBeforeDispatchAcrossAllSettleModes() throws Exception {
        A11y a = new A11y();
        AtomicInteger clicks = new AtomicInteger();
        Node btn = Node.of(APP, "android.widget.Button", 20, 100, 200, 160).click().text("Pay");
        shadowOf(btn.info).setOnPerformActionListener((action, args) -> {
            clicks.incrementAndGet();
            return true;
        });
        a.app("Live", Node.of(APP, "android.widget.FrameLayout", 0, 0, 320, 470).add(btn));

        // Simulate DroidPod being paused after initial RPC dispatch but before
        // input delivery: click() must refuse in normal, fast and none modes.
        TestApp.prefs().edit().putBoolean(Prefs.KEY_PAUSED, true).commit();
        for (String mode : new String[] {"normal", "fast", "none"}) {
            try {
                a.service.click(new JSONObject().put("text", "Pay").put("settle", mode));
                fail("click(settle=" + mode + ") must refuse when paused before delivery");
            } catch (BridgeException e) {
                assertEquals(mode, "paused", e.code);
                assertEquals(mode, BridgeException.NOT_SENT, e.outcome);
            }
        }
        assertEquals("no click may be delivered while paused", 0, clicks.get());

        // Same when a protected app window appears before input delivery.
        TestApp.prefs().edit().putBoolean(Prefs.KEY_PAUSED, false)
                .putBoolean(Prefs.KEY_SENSITIVE_GUARD, true).commit();
        a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Vault", new Rect(0, 300, 320, 470),
                Node.of("com.x8bit.bitwarden", "android.widget.FrameLayout", 0, 300, 320, 470));
        for (String mode : new String[] {"normal", "fast", "none"}) {
            try {
                a.service.click(new JSONObject().put("text", "Pay").put("settle", mode));
                fail("click(settle=" + mode + ") must refuse when protected app is on screen");
            } catch (BridgeException e) {
                assertEquals(mode, "blocked_app", e.code);
                assertEquals(mode, BridgeException.NOT_SENT, e.outcome);
            }
        }
        assertEquals("no click may be delivered over a protected app", 0, clicks.get());
    }

    @Test
    public void scrollNoneDoesNotFalselyReportReachedEndWhenActionSucceeded() throws Exception {
        A11y a = new A11y();
        Node list = Node.of(APP, "android.widget.RecyclerView", 0, 0, 320, 470).scroll();
        list.info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
        list.add(Node.of(APP, "android.widget.TextView", 10, 40, 200, 80).text("Row 1"));
        // Action returns true (scroll accepted), but the list hasn't re-laid out yet on the same frame.
        shadowOf(list.info).setOnPerformActionListener((action, args) -> true);
        a.app("Live", Node.of(APP, "android.widget.FrameLayout", 0, 0, 320, 470).add(list));

        JSONObject r = a.service.scroll(
                new JSONObject("{\"direction\":\"down\",\"settle\":\"none\"}"),
                SystemClock.uptimeMillis() + 10_000);
        assertEquals(BridgeException.SENT, r.getString("outcome"));
        assertEquals(1, r.getInt("scrolls"));
        assertFalse("single scroll with settle:none must not infer reached_end from unsettled fingerprint",
                r.optBoolean("reached_end", false));
    }

    @Test
    public void slowActionInFastModeStillGetsPostActionLayoutConfirmation() throws Exception {
        A11y a = new A11y();
        Node root = buttonScreen("Menu", 100);
        AccessibilityWindowInfo win = a.window(
                AccessibilityWindowInfo.TYPE_APPLICATION, "Live", new Rect(-40, 0, 280, 470), root);
        shadowOf(win).setActive(true);
        shadowOf(win).setFocused(true);
        shadowOf(a.service).setRootInActiveWindow(root.info);

        // Simulate an action that started 750ms ago (e.g. a 700ms long press) and
        // whose popup finishes sliding onto screen 100ms after the action finished.
        long finishedAt = SystemClock.uptimeMillis();
        long actionAt = finishedAt - 750;
        AtomicBoolean landed = new AtomicBoolean(false);
        onTick = () -> {
            if (!landed.get() && SystemClock.uptimeMillis() - finishedAt >= 100) {
                shadowOf(win).setBoundsInScreen(new Rect(0, 0, 320, 470));
                landed.set(true);
            }
        };

        JSONObject out = new JSONObject();
        a.service.finishAction(out, a.service.snapshot(), actionAt, new JSONObject("{\"settle\":\"fast\"}"));
        assertTrue("fast settle must still wait for post-action layout confirmation even when actionAt >= 700ms old",
                landed.get());
        assertTrue(out.has("screen"));
    }

    @Test
    public void waitForReturnTreeFalseWithExplicitSettleRunsSteadyScreen() throws Exception {
        A11y a = new A11y();
        Node root = buttonScreen("Done", 100);
        AccessibilityWindowInfo win = a.window(
                AccessibilityWindowInfo.TYPE_APPLICATION, "Live", new Rect(-40, 0, 280, 470), root);
        shadowOf(win).setActive(true);
        shadowOf(win).setFocused(true);
        shadowOf(a.service).setRootInActiveWindow(root.info);

        // The first look of all loads the code for it.
        a.service.waitFor(new JSONObject("{\"text\":\"Done\",\"return_tree\":false}"), SystemClock.uptimeMillis() + 10_000);
        long t0 = SystemClock.uptimeMillis();
        // Without explicit settle, return_tree:false skips steadyScreen and returns immediately.
        JSONObject plain = a.service.waitFor(
                new JSONObject("{\"text\":\"Done\",\"return_tree\":false}"), t0 + 10_000);
        long plainMs = SystemClock.uptimeMillis() - t0;
        assertTrue(plain.getBoolean("matched"));
        assertFalse(plain.has("screen"));
        assertTrue("return_tree:false without settle skips steadyScreen (was " + plainMs + "ms)", plainMs < 100);

        // With explicit settle:"fast", return_tree:false still waits for the sliding window to settle.
        long t1 = SystemClock.uptimeMillis();
        AtomicBoolean settled = new AtomicBoolean(false);
        onTick = () -> {
            if (!settled.get() && SystemClock.uptimeMillis() - t1 >= 120) {
                shadowOf(win).setBoundsInScreen(new Rect(0, 0, 320, 470));
                settled.set(true);
            }
        };
        JSONObject withSettle = a.service.waitFor(
                new JSONObject("{\"text\":\"Done\",\"return_tree\":false,\"settle\":\"fast\"}"), t1 + 10_000);
        assertTrue(withSettle.getBoolean("matched"));
        assertFalse("explicit settle with return_tree:false still omits screen", withSettle.has("screen"));
        assertTrue("explicit settle:fast must wait for sliding window to settle", settled.get());
    }

    private AccessibilityEvent keyboardOpens() {
        AccessibilityEvent ev = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED);
        ev.setPackageName("com.example.keyboard");
        ev.setClassName("android.inputmethodservice.SoftInputWindow");
        return ev;
    }

    /** The keyboard reports that it opens some time from now and is listed later; -1 for never. */
    private void keyboardComes(A11y a, long reportedIn, long listedIn) {
        long from = SystemClock.uptimeMillis();
        AtomicInteger step = new AtomicInteger();
        onTick = () -> {
            long t = SystemClock.uptimeMillis() - from;
            if (reportedIn >= 0 && t >= reportedIn && step.compareAndSet(0, 1)) a.service.onAccessibilityEvent(keyboardOpens());
            if (listedIn >= 0 && t >= listedIn && step.compareAndSet(1, 2)) {
                a.window(AccessibilityWindowInfo.TYPE_INPUT_METHOD, "Keyboard", new Rect(0, 300, 320, 470),
                        Node.of("com.example.keyboard", "Keyboard", 0, 300, 320, 470));
            }
        };
    }

    private static void editorOpen(A11y a, int inputType) {
        EditorInfo info = new EditorInfo();
        info.packageName = APP;
        info.inputType = inputType;
        ReflectionHelpers.setField(a.service, "currentEditor", new ImeEditor(info, null));
    }

    /** What the field reports with the next click. */
    private static void touchReported(A11y a) {
        ReflectionHelpers.setField(a.service, "fieldTouchedAt", SystemClock.uptimeMillis() + 50);
    }

    private static A11y form() {
        A11y a = new A11y();
        Node field = Node.of(APP, "android.widget.EditText", 20, 20, 300, 60).edit().click().focus().hint("Name");
        Node send = Node.of(APP, "android.widget.Button", 20, 100, 200, 160).click().text("Send");
        for (Node n : new Node[] {field, send}) shadowOf(n.info).setOnPerformActionListener((action, args) -> true);
        Node root = Node.of(APP, "android.widget.FrameLayout", 0, 0, 320, 470).add(field, send);
        a.app("Form", root);
        // Android's findFocus wants a node as Android hands it out.
        ReflectionHelpers.callInstanceMethod(root.info, "setSealed", ReflectionHelpers.ClassParameter.from(boolean.class, true));
        editorOpen(a, InputType.TYPE_CLASS_NUMBER);
        return a;
    }

    private static JSONObject click(A11y a, String params) throws Exception {
        long t = SystemClock.uptimeMillis();
        JSONObject out = a.service.click(new JSONObject(params));
        return out.put("took", SystemClock.uptimeMillis() - t).put("ime", out.getJSONObject("screen").getBoolean("ime_visible"));
    }

    @Test
    public void aClickIntoAFieldAnswersWithTheKeyboardItOpens() throws Exception {
        for (String settle : new String[] {"", ",\"settle\":\"fast\""}) {
            A11y a = form();
            keyboardComes(a, 450, 800);
            JSONObject out = click(a, "{\"hint\":\"Name\"" + settle + "}");
            assertTrue(settle + " " + out, out.getBoolean("ime"));
            onTick = null;
            // It is there now, so nothing waits for it.
            out = click(a, "{\"hint\":\"Name\"" + settle + "}");
            assertTrue(out.toString(), out.getLong("took") < 700);

            // The first field of a page becomes the keyboard's only after the screen has settled.
            A11y late = form();
            ReflectionHelpers.setField(late.service, "currentEditor", null);
            AccessibilityEvent touch = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_CLICKED);
            touch.setClassName("android.widget.EditText");
            keyboardComes(late, 600, 900);
            Runnable keyboard = onTick;
            long from = SystemClock.uptimeMillis();
            AtomicInteger step = new AtomicInteger();
            onTick = () -> {
                if (step.compareAndSet(0, 1)) late.service.onAccessibilityEvent(touch);
                if (SystemClock.uptimeMillis() - from >= 450 && step.compareAndSet(1, 2)) editorOpen(late, InputType.TYPE_CLASS_TEXT);
                keyboard.run();
            };
            out = click(late, "{\"hint\":\"Name\"" + settle + "}");
            assertTrue(settle + " " + out, out.getBoolean("ime"));

            a = form();
            keyboardComes(a, 450, 800);
            out = click(a, "{\"hint\":\"Name\",\"settle\":\"none\"}");
            assertFalse(out.toString(), out.getBoolean("ime"));
            assertTrue(out.toString(), out.getLong("took") < 300);
        }
    }

    @Test
    public void aKeyboardThatReportedItselfIsAwaitedAfterAnyInput() throws Exception {
        A11y a = form();
        ReflectionHelpers.setField(a.service, "currentEditor", null);
        keyboardComes(a, 100, 700);
        JSONObject out = new JSONObject();
        a.service.finishAction(out, a.service.snapshot(), SystemClock.uptimeMillis(), new JSONObject());
        assertTrue(out.toString(), out.getJSONObject("screen").getBoolean("ime_visible"));

        // One that says so and never appears holds up the answer for two seconds, and none after that.
        a = form();
        keyboardComes(a, 100, -1);
        long t = SystemClock.uptimeMillis();
        a.service.finishAction(new JSONObject(), a.service.snapshot(), t, new JSONObject());
        long first = SystemClock.uptimeMillis() - t;
        assertTrue("" + first, first > 2000 && first < 2600);
        t = SystemClock.uptimeMillis();
        a.service.finishAction(new JSONObject(), a.service.snapshot(), t, new JSONObject());
        assertTrue("" + (SystemClock.uptimeMillis() - t), SystemClock.uptimeMillis() - t < 600);
    }

    @Test
    public void aClickThatOpensNoKeyboardWaitsForNone() throws Exception {
        A11y a = form();
        JSONObject out = click(a, "{\"text\":\"Send\"}");
        assertTrue("a button beside the field: " + out, out.getLong("took") < 700);

        // An app with keys of its own shows no keyboard for its field. That is found out once.
        out = click(a, "{\"hint\":\"Name\"}");
        assertTrue(out.toString(), out.getLong("took") > 1100 && out.getLong("took") < 1700);
        out = click(a, "{\"hint\":\"Name\"}");
        assertTrue(out.toString(), out.getLong("took") < 700);
        a.service.onAccessibilityEvent(keyboardOpens());
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5));
        out = click(a, "{\"hint\":\"Name\"}");
        assertTrue("the keyboard opened since, so it may come again: " + out, out.getLong("took") > 1100);

        // A page that wants no keyboard, and a phone with keys.
        a = form();
        ReflectionHelpers.setField(a.service, "currentEditor", null);
        assertTrue(click(a, "{\"hint\":\"Name\"}").getLong("took") < 700);
        editorOpen(a, InputType.TYPE_NULL);
        assertTrue(click(a, "{\"hint\":\"Name\"}").getLong("took") < 700);
        // The field reports the touch and never becomes the keyboard's.
        touchReported(a);
        out = click(a, "{\"hint\":\"Name\"}");
        assertTrue(out.toString(), out.getLong("took") > 550 && out.getLong("took") < 1100);
        touchReported(a);
        assertTrue(click(a, "{\"hint\":\"Name\"}").getLong("took") < 700);
        RuntimeEnvironment.setQualifiers("+keysexposed-qwerty");
        a = form();
        out = click(a, "{\"hint\":\"Name\"}");
        assertTrue(a.service.getResources().getConfiguration() + " " + out, out.getLong("took") < 700);
    }

    /** The apps lay out their screens for the place of a keyboard a moment after it has gone, when nothing else moves. */
    @Test
    public void anAnswerShowsTheScreenWithoutTheKeyboardThatWent() throws Exception {
        for (String settle : new String[] {"{}", "{\"settle\":\"fast\"}"}) {
            A11y a = form();
            a.service.onAccessibilityEvent(keyboardOpens());
            Node list = Node.of(APP, "android.widget.ListView", 0, 160, 320, 300).text("Notes");
            Node root = Node.of(APP, "android.widget.FrameLayout", 0, 0, 320, 470).add(list);
            a.clear().app("Notes", root);
            ShadowSystemClock.advanceBy(Duration.ofSeconds(5));
            AccessibilityEvent gone = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOWS_CHANGED);
            ReflectionHelpers.setField(AccessibilityEvent.class, gone, "mWindowChangeTypes", AccessibilityEvent.WINDOWS_CHANGE_REMOVED);
            long from = SystemClock.uptimeMillis();
            AtomicInteger step = new AtomicInteger();
            onTick = () -> {
                long t = SystemClock.uptimeMillis() - from;
                if (t >= 100 && step.compareAndSet(0, 1)) a.service.onAccessibilityEvent(gone);
                if (t >= 380 && step.compareAndSet(1, 2)) list.info.setBoundsInScreen(new Rect(0, 160, 320, 470));
            };
            JSONObject out = new JSONObject();
            a.service.finishAction(out, a.service.snapshot(), from, new JSONObject(settle));
            long took = SystemClock.uptimeMillis() - from;
            String tree = out.getJSONObject("screen").getString("tree");
            assertTrue(settle + tree, tree.contains("[0,160,320,470]"));
            assertTrue(settle + " took " + took, took < 1000);
            onTick = null;
            ShadowSystemClock.advanceBy(Duration.ofSeconds(1));
            long t = SystemClock.uptimeMillis();
            a.service.finishAction(new JSONObject(), a.service.snapshot(), t, new JSONObject(settle));
            assertTrue("once", SystemClock.uptimeMillis() - t < 600);
        }
    }

    /** Android's copies of the nodes: they show what is new when they are asked for anew or dropped. */
    @Implements(AccessibilityNodeInfo.class)
    public static final class Copies extends ShadowAccessibilityNodeInfo {
        static final String ID = "test.id";
        static final Map<Integer, Node> all = new HashMap<>();
        /** Their texts and states are read anew as well. */
        static boolean texts;
        /** The page is gone: its nodes answer, and tell neither that they were in a page nor what they were in. */
        static boolean gone;
        @RealObject private AccessibilityNodeInfo copy;

        static Node of(String cls, String role, int left, int top, int right, int bottom) {
            Node n = Node.of(APP, cls, left, top, right, bottom);
            n.info.getExtras().putInt(ID, all.size() + 1);
            if (role != null) n.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", role);
            all.put(all.size() + 1, n);
            return n;
        }

        @Implementation
        protected boolean refresh() {
            Node n = all.get(copy.getExtras().getInt(ID));
            Rect b = new Rect();
            if (n != null) n.info.getBoundsInScreen(b);
            if (n != null) copy.setBoundsInScreen(b);
            if (n != null) copy.setChecked(n.info.isChecked());
            if (n != null && gone) {
                copy.getExtras().remove("AccessibilityNodeInfo.chromeRole");
                ReflectionHelpers.setField(ShadowAccessibilityNodeInfo.class, this, "parent", null);
            }
            if (n == null || !texts || n.info == copy) return true;
            copy.setText(n.info.getText());
            copy.setStateDescription(n.info.getStateDescription());
            copy.setVisibleToUser(n.info.isVisibleToUser());
            return true;
        }

        @Implementation
        @Override
        public int hashCode() {
            return copy.getExtras().getInt(ID);
        }
    }

    @Implements(AccessibilityService.class)
    public static final class CachingService extends ShadowAccessibilityService {
        static Runnable onClear = () -> { };

        @Implementation(minSdk = 33)
        protected boolean clearCache() {
            onClear.run();
            return true;
        }
    }

    /** A web page that is only laid out anew reports nothing, so Android goes on with its copies until they are dropped. */
    @Test
    @Config(shadows = CachingService.class)
    public void aReadOfAQuietScreenIsNotFromOldCopies() throws Exception {
        A11y a = new A11y();
        Node bar = Node.of(APP, "android.widget.Button", 20, 420, 120, 460).click().text("Send");
        a.app("Chat", Node.of(APP, "android.widget.FrameLayout", 0, 0, 320, 470).add(bar));
        int top = 420;
        try {
            for (String settle : new String[] {"normal", "fast", "none"}) {
                for (boolean find : new boolean[] {false, true}) {
                    int now = top -= 40;
                    ShadowSystemClock.advanceBy(Duration.ofSeconds(3));
                    CachingService.onClear = () -> bar.info.setBoundsInScreen(new Rect(20, now, 120, now + 40));
                    JSONObject out = find ? a.service.find(new JSONObject("{\"text\":\"Send\",\"settle\":\"" + settle + "\"}"))
                            : a.service.getTree(new JSONObject("{\"settle\":\"" + settle + "\"}"));
                    assertTrue(settle + " " + out, out.toString().contains("[20," + now + ",120," + (now + 40) + "]"));
                }
            }
        } finally {
            CachingService.onClear = () -> { };
        }
    }

    /** Android's copy of a button that only comes into sight again still says that nobody sees it. */
    @Test
    @Config(shadows = CachingService.class)
    public void aButtonIsLookedForAgainWithoutTheOldCopies() throws Exception {
        A11y a = new A11y();
        Node button = Node.of(APP, "android.widget.Button", 20, 420, 120, 460).click().text("Pen");
        a.app("Note", Node.of(APP, "android.widget.FrameLayout", 0, 0, 320, 470).add(button));
        button.info.setVisibleToUser(false);
        ShadowSystemClock.advanceBy(Duration.ofSeconds(3));
        try {
            CachingService.onClear = () -> button.info.setVisibleToUser(true);
            JSONObject out = a.service.click(new JSONObject("{\"text\":\"Pen\",\"return_tree\":false}"));
            assertEquals(out.toString(), "sent", out.getString("outcome"));
        } finally {
            CachingService.onClear = () -> { };
        }
    }

    public static final class WebForm extends PhoneAccessibilityService {
        static Node field;

        @Override
        public AccessibilityNodeInfo findFocus(int focus) {
            return AccessibilityNodeInfo.obtain(field.info);
        }
    }

    /**
     * The view of a page gives way to the keyboard at once, the page in it is laid out some time later and does not
     * report it: until then its lower bar stands behind the keyboard.
     */
    @Test
    @Config(shadows = Copies.class)
    public void anAnswerShowsAWebPageLaidOutBesideTheKeyboard() throws Exception {
        for (String settle : new String[] {"{}", "{\"settle\":\"fast\"}"}) {
            int pageIn = settle.equals("{}") ? 900 : 550;
            Copies.all.clear();
            A11y a = new A11y(WebForm.class);
            Node view = Copies.of("android.webkit.WebView", null, 0, 40, 320, 470), page = Copies.of("android.webkit.WebView", "rootWebArea", 0, 40, 320, 470);
            Node field = Copies.of("android.widget.EditText", "textField", 20, 420, 200, 460).edit().click().focus().hint("Message");
            Node bar = Copies.of("android.widget.Button", "button", 220, 420, 300, 460).click().text("Send");
            Node root = Copies.of("android.widget.FrameLayout", null, 0, 0, 320, 470).add(view.add(page.add(field, bar)));
            WebForm.field = field;
            a.app("Chat", root);
            keyboardComes(a, 100, 150);
            Runnable keyboard = onTick;
            long from = SystemClock.uptimeMillis();
            onTick = () -> {
                keyboard.run();
                long t = SystemClock.uptimeMillis() - from;
                if (t >= 150) view.info.setBoundsInScreen(new Rect(0, 40, 320, 300));
                if (t < pageIn) return;
                page.info.setBoundsInScreen(new Rect(0, 40, 320, 301));
                bar.info.setBoundsInScreen(new Rect(220, 250, 300, 290));
            };
            JSONObject out = new JSONObject();
            a.service.finishAction(out, a.service.snapshot(), from, new JSONObject(settle));
            long took = SystemClock.uptimeMillis() - from;
            assertTrue(settle + out, out.toString().contains("[220,250,300,290]"));
            assertTrue(settle + " took " + took, took < pageIn + 500);

            // It goes: the page has its whole place back.
            AccessibilityEvent gone = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOWS_CHANGED);
            ReflectionHelpers.setField(AccessibilityEvent.class, gone, "mWindowChangeTypes", AccessibilityEvent.WINDOWS_CHANGE_REMOVED);
            long back = SystemClock.uptimeMillis();
            AtomicInteger step = new AtomicInteger();
            onTick = () -> {
                long t = SystemClock.uptimeMillis() - back;
                if (t >= 50 && step.compareAndSet(0, 1)) {
                    a.clear().app("Chat", root);
                    view.info.setBoundsInScreen(new Rect(0, 40, 320, 470));
                    a.service.onAccessibilityEvent(gone);
                }
                if (t < pageIn + 100) return;
                page.info.setBoundsInScreen(new Rect(0, 40, 320, 470));
                bar.info.setBoundsInScreen(new Rect(220, 420, 300, 460));
            };
            out = new JSONObject();
            a.service.finishAction(out, a.service.snapshot(), back, new JSONObject(settle));
            assertTrue(settle + out, out.toString().contains("[220,420,300,460]"));

            // Only a part of this view is on the screen: its page never ends where it does. That is found out once.
            onTick = null;
            a.window(AccessibilityWindowInfo.TYPE_INPUT_METHOD, "Keyboard", new Rect(0, 300, 320, 470), Node.of("com.example.keyboard", "Keyboard", 0, 300, 320, 470));
            view.info.setBoundsInScreen(new Rect(0, 40, 320, 200));
            long[] ms = new long[2];
            for (int i = 0; i < 2; i++) {
                long t = SystemClock.uptimeMillis();
                a.service.finishAction(new JSONObject(), a.service.snapshot(), t, new JSONObject(settle));
                ms[i] = SystemClock.uptimeMillis() - t;
            }
            assertTrue(settle + " first " + ms[0], ms[0] < 2000);
            assertTrue(settle + " then " + ms[1] + " after " + ms[0], ms[1] < 600 && ms[1] < ms[0] - 200);
        }
    }

    /**
     * A browser's page can end above the lower edge of the view around it, where the browser's own bar is. That is found
     * out once, not with every keyboard that goes: beside the keyboard such a page does fit.
     */
    @Test
    @Config(shadows = Copies.class)
    public void aPageThatEndsAboveItsViewIsWaitedForOnce() throws Exception {
        Copies.all.clear();
        A11y a = new A11y(WebForm.class);
        Node view = Copies.of("android.widget.FrameLayout", null, 0, 40, 320, 470), page = Copies.of("android.webkit.WebView", "rootWebArea", 0, 40, 320, 410);
        Node field = Copies.of("android.widget.EditText", "textField", 20, 100, 200, 140).edit().click().focus().hint("Message");
        Node root = Copies.of("android.widget.FrameLayout", null, 0, 0, 320, 470).add(view.add(page.add(field)));
        WebForm.field = field;
        AccessibilityEvent gone = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOWS_CHANGED);
        ReflectionHelpers.setField(AccessibilityEvent.class, gone, "mWindowChangeTypes", AccessibilityEvent.WINDOWS_CHANGE_REMOVED);
        long[] ms = new long[2];
        for (int i = 0; i < 2; i++) {
            a.clear().app("Chat", root);
            a.window(AccessibilityWindowInfo.TYPE_INPUT_METHOD, "Keyboard", new Rect(0, 300, 320, 470), Node.of("com.example.keyboard", "Keyboard", 0, 300, 320, 470));
            view.info.setBoundsInScreen(new Rect(0, 40, 320, 300));
            page.info.setBoundsInScreen(new Rect(0, 40, 320, 240));
            ShadowSystemClock.advanceBy(Duration.ofSeconds(5));
            a.service.finishAction(new JSONObject(), a.service.snapshot(), SystemClock.uptimeMillis(), new JSONObject());
            a.clear().app("Chat", root);
            view.info.setBoundsInScreen(new Rect(0, 40, 320, 470));
            page.info.setBoundsInScreen(new Rect(0, 40, 320, 410));
            a.service.onAccessibilityEvent(gone);
            long t = SystemClock.uptimeMillis();
            a.service.finishAction(new JSONObject(), a.service.snapshot(), t, new JSONObject());
            ms[i] = SystemClock.uptimeMillis() - t;
        }
        assertTrue("first " + ms[0], ms[0] >= 1000 && ms[0] < 2500);
        assertTrue("then " + ms[1] + " after " + ms[0], ms[1] < ms[0] - 500);
    }

    /** The button of a search bar: the field it opens gets the focus, and the keyboard follows. */
    @Test
    public void aClickThatLeadsToAFieldWaitsForItsKeyboard() throws Exception {
        A11y a = form();
        keyboardComes(a, 500, 800);
        ReflectionHelpers.setField(a.service, "fieldOpenedAt", SystemClock.uptimeMillis() + 200);
        JSONObject out = click(a, "{\"text\":\"Send\"}");
        assertTrue(out.toString(), out.getBoolean("ime"));

        a = form();
        ReflectionHelpers.setField(a.service, "fieldOpenedAt", SystemClock.uptimeMillis() + 200);
        out = click(a, "{\"text\":\"Send\"}");
        assertTrue("a screen that opens without a keyboard: " + out, out.getLong("took") < 1300);
    }

    /** Carries out every gesture at once, tells where it went, and then what comes of it. */
    private static void touches(A11y a, java.util.List<String> at, Runnable then) {
        ReflectionHelpers.setField(shadowOf(a.service), "gesturesDispatched", new java.util.ArrayList<ShadowAccessibilityService.GestureDispatch>() {
            @Override
            public boolean add(ShadowAccessibilityService.GestureDispatch d) {
                android.graphics.RectF r = new android.graphics.RectF();
                d.description().getStroke(0).getPath().computeBounds(r, true);
                at.add(Math.round(r.left) + "," + Math.round(r.top));
                then.run();
                d.callback().onCompleted(d.description());
                return super.add(d);
            }
        });
    }

    private static AccessibilityEvent contentEventOf(int window) {
        AccessibilityEvent e = contentEvent();
        ReflectionHelpers.setField(android.view.accessibility.AccessibilityRecord.class, e, "mSourceWindowId", window);
        return e;
    }

    /** One tap on the plan of a map: so long after it the text beside it changes, or never (-1). */
    private JSONObject tapOnPlan(int after, String more) throws Exception {
        A11y a = new A11y();
        Node chosen = Node.of(APP, "android.widget.TextView", 0, 400, 320, 440).text("1 of 2 chosen");
        a.app("Plan", Node.of(APP, "android.widget.FrameLayout", 0, 0, 320, 470).add(Node.of(APP, "android.view.View", 0, 0, 320, 400), chosen));
        int id = a.service.getWindows().get(0).getId();
        // The clock in the status bar goes on whatever the tap does.
        AccessibilityWindowInfo bar = a.window(AccessibilityWindowInfo.TYPE_SYSTEM, "Status bar", new Rect(0, 0, 320, 10), null);
        a.service.getTree(new JSONObject());
        long[] tapped = {0};
        AtomicInteger step = new AtomicInteger();
        touches(a, new java.util.ArrayList<>(), () -> tapped[0] = SystemClock.uptimeMillis());
        onTick = () -> {
            if (tapped[0] == 0) return;
            long t = SystemClock.uptimeMillis() - tapped[0];
            if (t >= 20 && step.compareAndSet(0, 1)) a.service.onAccessibilityEvent(contentEventOf(bar.getId()));
            if (after < 0 || t < after || !step.compareAndSet(1, 2)) return;
            chosen.text("2 of 2 chosen");
            a.service.onAccessibilityEvent(contentEventOf(id));
        };
        long t = SystemClock.uptimeMillis();
        JSONObject out = a.service.click(new JSONObject("{\"x\":100,\"y\":200" + more + "}"));
        onTick = null;
        return out.put("took", SystemClock.uptimeMillis() - t);
    }

    /** What knows a double tap acts on a single one only when no second one has come. */
    @Test
    public void aTapThatIsActedOnLateIsAnsweredAfterThat() throws Exception {
        JSONObject out = tapOnPlan(300, "");
        assertTrue(out.toString(), out.getJSONObject("screen").getString("tree").contains("2 of 2"));
        assertFalse(out.toString(), out.has("tree_unchanged"));
        assertTrue(out.toString(), out.getLong("took") < 750);

        out = tapOnPlan(-1, "");
        assertTrue(out.toString(), out.getBoolean("tree_unchanged"));
        assertTrue(out.toString(), out.getLong("took") >= 500 && out.getLong("took") < 680);

        // Where something happens at once, where the call wants no wait, and where a finger rests, all is as it was.
        for (String[] c : new String[][] {{"25", ""}, {"-1", ",\"settle\":\"fast\""}, {"-1", ",\"settle\":\"none\""},
                {"-1", ",\"return_tree\":false"}, {"-1", ",\"return_tree\":false,\"settle\":\"normal\""}, {"-1", ",\"long_click\":true,\"settle\":\"fast\""},
                {"-1", ",\"long_click\":true,\"return_tree\":false"}, {"-1", ",\"double_click\":true"}}) {
            out = tapOnPlan(Integer.parseInt(c[0]), c[1]);
            assertTrue(c[0] + c[1] + out, out.getLong("took") < 450);
        }

        // Tree and picture are of one moment, as after a drag.
        out = tapOnPlan(450, ",\"return_screenshot\":true");
        assertTrue(out.toString(), out.getJSONObject("screen").getString("tree").contains("2 of 2"));
        assertTrue(out.toString(), out.getLong("took") >= 690 && out.getLong("took") < 950);
        assertTrue(tapOnPlan(-1, ",\"return_screenshot\":true,\"settle\":\"fast\"").getLong("took") < 450);
    }

    /** My Files marks the file at once, and opens its menu when the answer was out already. */
    @Test
    public void aMenuThatComesLateAfterALongPressIsInTheAnswer() throws Exception {
        for (int after : new int[] {900, 1100, -1}) {
            A11y a = new A11y();
            Node file = Node.of(APP, "android.widget.TextView", 0, 100, 320, 160).click().text("notes.txt");
            file.info.setLongClickable(true);
            a.app("Files", Node.of(APP, "android.widget.FrameLayout", 0, 0, 320, 470).add(file));
            long[] pressed = {0};
            shadowOf(file.info).setOnPerformActionListener((action, args) -> {
                pressed[0] = SystemClock.uptimeMillis();
                return true;
            });
            Node menu = Node.of(APP, "android.widget.FrameLayout", 40, 100, 200, 300).add(Node.of(APP, "android.widget.TextView", 40, 100, 200, 140).click().text("Rename"));
            AtomicBoolean open = new AtomicBoolean(false);
            onTick = () -> {
                if (after < 0 || pressed[0] == 0 || SystemClock.uptimeMillis() - pressed[0] < after || !open.compareAndSet(false, true)) return;
                AccessibilityWindowInfo w = a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Menu", new Rect(40, 100, 200, 300), menu);
                java.util.List<AccessibilityWindowInfo> all = new java.util.ArrayList<>(a.service.getWindows());
                all.remove(w);
                all.add(0, w);
                shadowOf(w).setActive(true);
                shadowOf(a.service).setWindows(all);
                shadowOf(a.service).setRootInActiveWindow(menu.info);
                a.service.onAccessibilityEvent(contentEventOf(w.getId()));
            };
            long t = SystemClock.uptimeMillis();
            JSONObject out = a.service.click(new JSONObject("{\"text\":\"notes.txt\",\"long_click\":true}")
                    .put("return_screenshot", after == 1100));
            long took = SystemClock.uptimeMillis() - t;
            onTick = null;
            assertEquals(out.toString(), after > 0, out.getJSONObject("screen").getString("tree").contains("Rename"));
            assertTrue(after + " took " + took, took >= (after < 0 ? 1450 : after) && took < 2300);
        }
    }

    /** Takes pictures, and keeps what each of them shows of the plan. */
    public static class Camera extends PhoneAccessibilityService {
        final java.util.List<String> shows = new java.util.ArrayList<>();
        Node subject;
        /** Runs once, right after the method of that name has first looked which windows there are. */
        volatile Runnable afterLook;
        String looksIn;

        @Override public java.util.List<AccessibilityWindowInfo> getWindows() {
            java.util.List<AccessibilityWindowInfo> ws = super.getWindows();
            Runnable then = afterLook;
            if (then == null || !java.util.Arrays.toString(new Throwable().getStackTrace()).contains("." + looksIn + "(")) return ws;
            afterLook = null;
            ws = new java.util.ArrayList<>(ws);
            then.run();
            return ws;
        }

        @Override public void takeScreenshot(int display, java.util.concurrent.Executor executor, TakeScreenshotCallback cb) {
            shows.add(String.valueOf(subject.info.getText()));
            cb.onSuccess(null);
        }

        @Override android.graphics.Bitmap screenshotBitmap(ScreenshotResult result, Screenshot shot) {
            return softBitmap(result);
        }

        @Override android.graphics.Bitmap softBitmap(ScreenshotResult result) {
            return android.graphics.Bitmap.createBitmap(320, 470, android.graphics.Bitmap.Config.ARGB_8888);
        }
    }

    private static final String BARE = "\"return_tree\":false", AT = "\"x\":100,\"y\":200,";
    private A11y split;
    private Camera camera;
    private RpcDispatcher rpc;
    private Node seats;
    private volatile long touchedAt;

    /**
     * A plan on the left and another app on the right. So long after a touch the text of the plan changes; when it says
     * so at once, something in the app has reported by then.
     */
    private void plan(int after, boolean atOnce) throws Exception {
        onTick = null;
        A11y.reset();
        split = new A11y(Camera.class);
        camera = (Camera) split.service;
        PhoneAccessibilityService.instance = camera;
        rpc = new RpcDispatcher(camera);
        seats = Node.of(APP, "android.widget.TextView", 0, 400, 150, 440).text("0 chosen");
        camera.subject = seats;
        Node root = Node.of(APP, "android.widget.FrameLayout", 0, 0, 150, 470).add(Node.of(APP, "android.view.View", 0, 0, 150, 400), seats);
        AccessibilityWindowInfo left = split.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Plan", new Rect(0, 0, 150, 470), root);
        shadowOf(left).setActive(true);
        shadowOf(left).setFocused(true);
        shadowOf(camera).setRootInActiveWindow(root.info);
        split.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Mail", new Rect(170, 0, 320, 470),
                Node.of("com.example.mail", "android.widget.FrameLayout", 170, 0, 320, 470)
                        .add(Node.of("com.example.mail", "android.widget.TextView", 170, 100, 320, 140).text("Inbox")));
        touchedAt = 0;
        AtomicInteger step = new AtomicInteger();
        touches(split, new java.util.ArrayList<>(), () -> {
            touchedAt = SystemClock.uptimeMillis();
            step.set(0);
        });
        onTick = () -> {
            long touched = touchedAt, t = SystemClock.uptimeMillis() - touched;
            if (touched == 0) return;
            if (atOnce && step.compareAndSet(0, 1)) camera.onAccessibilityEvent(contentEventOf(left.getId()));
            if (t < after || step.get() == 2) return;
            step.set(2);
            seats.text("1 chosen");
            camera.onAccessibilityEvent(contentEventOf(left.getId()));
        };
    }

    private long took;

    private JSONObject ask(String client, String action, String params) throws Exception {
        InputPauseGuard.begin(camera); // as BridgeService runs it
        long t = SystemClock.uptimeMillis();
        JSONObject out = rpc.dispatch(action, new JSONObject("{" + params + "}").put(RpcDispatcher.PARAM_CALLER_ID, client), t + 10_000, client, 0);
        took = SystemClock.uptimeMillis() - t;
        InputPauseGuard.end();
        assertFalse(action + params + out, out.has("error_code"));
        return out;
    }

    /** What a picture shows, and that it waited for that or not. */
    private void picture(String what, String client, String params, String shows, boolean waits) throws Exception {
        look(what, client, "screenshot", params, shows, waits);
    }

    private JSONObject look(String what, String client, String action, String params, String shows, boolean waits) throws Exception {
        JSONObject out = ask(client, action, params);
        assertEquals(what, shows, camera.shows.get(camera.shows.size() - 1));
        long since = SystemClock.uptimeMillis() - touchedAt;
        if (waits) assertTrue(what + " " + since, since >= 690 && since < 1000);
        else assertTrue(what + " took " + took, took < 450); // encoding it can take a while here
        return out;
    }

    private void tree(String what, String params, String shows, boolean waits) throws Exception {
        String tree = ask("a", "get_tree", params).getJSONObject("screen").getString("tree");
        assertTrue(what + tree, tree.contains(shows));
        long since = SystemClock.uptimeMillis() - touchedAt;
        // The old state is proof enough that it did not wait, on a slow machine too.
        assertTrue(what + " took " + took + ", since the touch " + since, waits ? since < 900 : took < 300 || shows.equals("0 chosen"));
    }

    /** What a tap with return_tree:false brings late is in the picture or tree that the client asks for next, and only there. */
    @Test
    public void theNextLookMakesUpForTheWaitThatATapLeftOut() throws Exception {
        String direct = "\"_direct\":true", none = ",\"settle\":\"none\"", fast = ",\"settle\":\"fast\"";
        // The first picture of all takes half a second longer here.
        for (int i = 0; i < 2; i++) {
            plan(300, false);
            ask("a", "click", AT + BARE);
            ask("a", "screenshot", "");
        }
        for (String settle : new String[] {"", ",\"settle\":\"normal\"", fast}) {
            plan(300, false);
            ask("a", "click", AT + BARE + settle);
            picture("at once" + settle, "a", "", "1 chosen", true);
            picture("the second one" + settle, "a", "", "1 chosen", false);
            plan(400, false);
            ask("a", "click", AT + BARE + settle);
            tree("at once" + settle, direct, "1 chosen", true);
            picture("after the tree" + settle, "a", "", "1 chosen", false);
        }
        // A button reports the tap itself at once, what it does comes later.
        plan(180, true);
        ask("a", "click", AT + BARE);
        Thread.sleep(40);
        tree("a button", direct, "1 chosen", true);

        // Who took the time already gets the picture or the tree at once.
        plan(300, false);
        ask("a", "click", AT + BARE);
        Thread.sleep(800);
        tree("0.8 s later", direct, "1 chosen", false);
        picture("0.8 s later", "a", "", "1 chosen", false);

        // Who asks for no wait gets none, nor does a script's read().
        for (String[] c : new String[][] {{BARE + none, direct}, {BARE, ""}, {BARE, direct + none}, {BARE, direct + fast},
                {BARE + ",\"long_click\":true", direct}, {BARE + ",\"double_click\":true", direct}}) {
            plan(300, false);
            ask("a", "click", AT + c[0]);
            tree(c[0] + c[1], c[1], "0 chosen", false);
        }
        plan(300, false);
        ask("a", "click", AT + BARE + none);
        picture(none, "a", "", "0 chosen", false);
        // The picture that comes with a click takes its time as before.
        plan(300, false);
        ask("a", "click", AT + BARE + fast + ",\"return_screenshot\":true");
        picture("of the click", "a", "", "0 chosen", false);
    }

    private static final String[][] LOOKS = {{"screenshot", ""}, {"get_pixels", "\"points\":[{\"x\":5,\"y\":420}]"}, {"ocr", ""}};

    /**
     * The three ways to look at the picture agree, after every kind of click: with return_screenshot each of them has its
     * picture wait. A script's pixels() and ocr() carry no mark, and do not.
     */
    @Test
    public void pixelsAndTextOfThePictureAreAsLateAsThePicture() throws Exception {
        plan(300, false);
        ask("a", "ocr", ""); // reads its network once
        String[][] clicks = {{AT, "gesture_xy"}, {AT + "\"double_click\":true,", "gesture_double_tap_xy"}, {AT + "\"long_click\":true,", "gesture_xy"},
                {"\"text\":\"0 chosen\",", "accessibility_action"}, {"\"text\":\"0 chosen\",\"double_click\":true,", "gesture_double_tap"}};
        for (String[] click : clicks) {
            for (String[] l : LOOKS) {
                String what = l[0] + " after " + click[0];
                for (boolean direct : new boolean[] {true, false}) {
                    if (!direct && "screenshot".equals(l[0])) continue; // a script takes none
                    plan(300, false);
                    seats.click();
                    shadowOf(seats.info).setOnPerformActionListener((action, args) -> {
                        touchedAt = SystemClock.uptimeMillis();
                        return true;
                    });
                    assertEquals(what, click[1], ask("a", "click", click[0] + BARE).getString("method"));
                    if (direct) tree(what, "\"_direct\":true,\"settle\":\"fast\"", "0 chosen", false); // a tree that does not wait leaves the note
                    String params = l[1] + (direct && !"screenshot".equals(l[0]) ? (l[1].isEmpty() ? "" : ",") + "\"_direct\":true" : "");
                    look(what, "a", l[0], params, direct ? "1 chosen" : "0 chosen", direct);
                    if (direct) look(what + ", the second time", "a", l[0], params, "1 chosen", false);
                }
            }
        }
    }

    /** Bad arguments are told at once and leave the wait to the call that is right. What the touch did to the window counts. */
    @Test
    public void pixelsAndTextAreOfTheWindowAsItIsAfterTheWait() throws Exception {
        String direct = "\"_direct\":true,\"window\":\"left\"";
        for (String[] l : new String[][] {{"get_pixels", ",\"points\":[{\"x\":5,\"y\":20}]", ",\"points\":[]"}, {"ocr", "", ",\"region\":4"}}) {
            // When the window goes: before the call, after its first look, or while it waits. The next one is there 150 ms later.
            for (int gone : new int[] {0, 1, 200}) {
                plan(500, false);
                ask("a", "click", AT + BARE + ",\"window\":\"left\"");
                InputPauseGuard.begin(camera);
                long t = SystemClock.uptimeMillis();
                JSONObject bad = rpc.dispatch(l[0], new JSONObject("{" + direct + l[2] + "}").put(RpcDispatcher.PARAM_CALLER_ID, "a"), t + 10_000, "a", 0);
                InputPauseGuard.end();
                assertEquals(bad.toString(), "invalid_args", bad.optString("error_code"));
                assertTrue("at once", SystemClock.uptimeMillis() - t < 150);
                Runnable change = onTick;
                long[] goneAt = {Long.MAX_VALUE - 200};
                Runnable go = () -> {
                    split.clear();
                    goneAt[0] = SystemClock.uptimeMillis();
                };
                if (gone == 0) go.run();
                camera.looksIn = "ocr".equals(l[0]) ? "runOcr" : "getPixels";
                if (gone == 1) camera.afterLook = go;
                AtomicInteger step = new AtomicInteger(gone == 200 ? 0 : 1);
                onTick = () -> {
                    if (SystemClock.uptimeMillis() >= touchedAt + gone && step.compareAndSet(0, 1)) go.run();
                    if (SystemClock.uptimeMillis() >= goneAt[0] + 150 && step.compareAndSet(1, 2)) {
                        AccessibilityWindowInfo next = split.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Plan", new Rect(0, 0, 160, 470),
                                Node.of(APP, "android.widget.FrameLayout", 0, 0, 160, 470));
                        shadowOf(next).setActive(true);
                        shadowOf(next).setFocused(true);
                    }
                    change.run();
                };
                JSONObject out = look(l[0] + " " + gone, "a", l[0], direct + l[1], "1 chosen", true);
                assertEquals(out.toString(), "[0,0,160,470]", out.getJSONObject("window").getJSONArray("bounds").toString());
            }
        }
    }

    /** Only the client that touched waits, only for the window it touched, and only while that was its last input. */
    @Test
    public void onlyALookAtWhatTheClientTouchedWaits() throws Exception {
        plan(300, false);
        ask("b", "screenshot", ""); // the first picture of all loads what encodes it
        plan(300, false);
        ask("a", "click", AT + BARE);
        picture("another client", "b", "", "0 chosen", false);
        picture("its own", "a", "", "1 chosen", true);

        plan(300, false);
        ask("a", "click", AT + BARE + ",\"window\":\"left\"");
        picture("beside", "a", "\"window\":\"right\"", "0 chosen", false);
        picture("there", "a", "\"window\":\"left\"", "1 chosen", true);

        plan(300, false);
        ask("a", "click", AT + BARE);
        ask("a", "click", AT + BARE + ",\"settle\":\"none\"");
        picture("another input since", "a", "", "0 chosen", false);

        plan(300, false);
        ask("a", "click", AT + BARE);
        PhoneAccessibilityService.forgetClient("a");
        picture("access ended", "a", "", "0 chosen", false);

        // The page that a tap opens in place of the one it was on.
        plan(300, false);
        ask("a", "click", AT + BARE + ",\"window\":\"left\"");
        shadowOf(camera.getWindows().get(0)).setId(40);
        picture("the next page", "a", "\"window\":\"left\"", "1 chosen", true);
    }

    /** The wait comes after the first look at what may be shown, so there is a second one before the picture. */
    @Test
    public void whatComesUpDuringTheWaitIsNotPictured() throws Exception {
        for (String[] l : LOOKS) {
            plan(200, false);
            ask("a", "click", AT + BARE);
            AtomicBoolean up = new AtomicBoolean();
            onTick = () -> {
                if (SystemClock.uptimeMillis() - touchedAt < 200 || !up.compareAndSet(false, true)) return;
                split.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Vault", new Rect(0, 0, 320, 470),
                        Node.of("com.x8bit.bitwarden", "android.widget.FrameLayout", 0, 0, 320, 470));
            };
            InputPauseGuard.begin(camera);
            JSONObject out = rpc.dispatch(l[0], new JSONObject("{" + l[1] + "}").put("_direct", true).put(RpcDispatcher.PARAM_CALLER_ID, "a"),
                    SystemClock.uptimeMillis() + 10_000, "a", 0);
            InputPauseGuard.end();
            assertTrue("it waited", up.get());
            assertEquals(out.toString(), "blocked_app", out.optString("error_code"));
            assertEquals("nothing was taken", 0, camera.shows.size());
        }
    }

    @Test
    public void aPictureAskedForAfterADragTakesItsTimeToo() throws Exception {
        String drag = "\"x1\":20,\"y1\":20,\"x2\":20,\"y2\":300,\"hold_ms\":0,\"duration_ms\":100";
        for (String how : new String[] {"," + BARE, "," + BARE + ",\"settle\":\"fast\"", ""}) {
            plan(600, false);
            ask("a", "drag", drag + how);
            tree("no tap" + how, "\"_direct\":true", "0 chosen", false);
            picture("after a drag" + how, "a", "", "1 chosen", true);
            plan(600, false);
            ask("a", "drag", drag + how);
            look("pixels after a drag" + how, "a", "get_pixels", LOOKS[1][1] + ",\"_direct\":true", "1 chosen", true);
        }
        plan(600, false);
        ask("a", "drag", drag + "," + BARE + ",\"settle\":\"none\"");
        picture("none", "a", "", "0 chosen", false);
    }

    /** The finger is down for 2.3 s, or the app takes as long to answer, and half a second later there is the button. */
    @Test
    public void theNextStepLooksAgainForWhatALongInputBrings() throws Exception {
        String drag = "\"x1\":20,\"y1\":20,\"x2\":20,\"y2\":300,\"duration_ms\":2300,\"return_tree\":false";
        for (String[] input : new String[][] {{"drag", drag + ",\"hold_ms\":0"}, {"drag", drag + ",\"hold_ms\":600"}, {"click", "\"text\":\"Open\"," + BARE}}) {
            // A computer that stands still for that half second has the button there too early.
            for (int left = 2; ; left--) {
                plan(500, false);
                Runnable slow = () -> {
                    ShadowSystemClock.advanceBy(Duration.ofMillis(2300));
                    touchedAt = SystemClock.uptimeMillis();
                };
                touches(split, new java.util.ArrayList<>(), slow);
                seats.click().text("Open");
                shadowOf(seats.info).setOnPerformActionListener((action, args) -> {
                    if ("Open".contentEquals(seats.info.getText())) slow.run();
                    return true;
                });
                assertEquals("sent", ask("a", input[0], input[1]).getString("outcome"));
                if (left > 0 && "1 chosen".contentEquals(seats.info.getText())) continue;
                assertEquals(input[0] + input[1], "sent", ask("a", "click", "\"text\":\"1 chosen\"," + BARE).getString("outcome"));
                assertTrue(input[0] + " " + took, took >= 400 && took < 900);
                break;
            }
        }
    }

    /** Two quick clicks on a button that the first one moves 60 ms later, as Android hears it. Where the second one touched. */
    private String quickClicks(boolean web, String first, String second, long[] took) throws Exception {
        A11y a = new A11y();
        Node next = Node.of(APP, "android.widget.Button", 20, 100, 200, 160).click().text("Next month");
        Node page = Node.of(APP, web ? "android.webkit.WebView" : "android.widget.FrameLayout", 0, 0, 320, 470).add(next);
        if (web) for (Node n : new Node[] {page, next}) n.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "button");
        a.app("Calendar", Node.of(APP, "android.widget.FrameLayout", 0, 0, 320, 470).add(page));
        java.util.List<String> at = new java.util.ArrayList<>();
        long[] clicked = {0};
        Runnable click = () -> clicked[0] = SystemClock.uptimeMillis();
        touches(a, at, click);
        shadowOf(next.info).setOnPerformActionListener((action, args) -> {
            at.add("action");
            click.run();
            return true;
        });
        onTick = () -> {
            if (at.size() != 1 || SystemClock.uptimeMillis() - clicked[0] < 60) return;
            Rect b = new Rect();
            next.info.getBoundsInScreen(b);
            if (b.top == 300) return;
            next.info.setBoundsInScreen(new Rect(20, 300, 200, 360));
            a.service.onAccessibilityEvent(contentEvent());
        };
        a.service.click(new JSONObject("{\"text\":\"Next month\"" + first + "}"));
        long t = SystemClock.uptimeMillis();
        assertEquals("sent", a.service.click(new JSONObject("{\"text\":\"Next month\"" + second + "}")).getString("outcome"));
        took[0] = SystemClock.uptimeMillis() - t;
        onTick = null;
        return at.get(1);
    }

    @Test
    public void aQuickClickWaitsForWhereTheClickBeforeHasMovedTheButton() throws Exception {
        String quick = ",\"return_tree\":false", none = quick + ",\"settle\":\"none\"";
        long[] took = {0};
        assertEquals("110,330", quickClicks(true, quick, quick, took));
        assertTrue("" + took[0], took[0] >= 60 && took[0] < 350);
        // Who asks for no wait gets none, and an app needs none: its button gets the click as an action.
        for (String[] c : new String[][] {{none, quick}, {quick, none}}) {
            assertEquals("110,130", quickClicks(true, c[0], c[1], took));
            assertTrue("" + took[0], took[0] < 60);
        }
        assertEquals("action", quickClicks(false, quick, quick, took));
        assertTrue("" + took[0], took[0] < 60);
    }
}
