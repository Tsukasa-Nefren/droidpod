package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.content.ComponentName;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.res.Resources;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowPackageManager;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

/**
 * Calls beside an app that answers slowly or not at all. tsfunnel waits 20 s for a call with 15 s, so whatever the
 * app does, the answer is there before that, says what became of the input, and leaves the phone free for the next one.
 */
@RunWith(RobolectricTestRunner.class)
@Config(shadows = {SlowApps.Window.class, SlowApps.View.class, SlowApps.Service.class})
public class HangingAppTest {
    private static final String APP = "com.example.app";
    private static final String OTHER = "com.example.other";
    private static final String VAULT = "com.x8bit.bitwarden";
    private static final int APPLICATION = AccessibilityWindowInfo.TYPE_APPLICATION;
    private static final long BUDGET_MS = 15_000, LATEST_MS = 18_000;

    private static final String[][] READS = {
            {"get_tree", "{}"}, {"find", "{\"text\":\"Row 3\"}"}, {"wait", "{\"text\":\"Nowhere\",\"timeout_ms\":3000}"},
            {"screenshot", "{}"}, {"get_pixels", "{\"points\":[{\"x\":10,\"y\":10}]}"}, {"ocr", "{}"}};
    private static final String[][] INPUTS = {
            {"click", "{\"text\":\"Row 3\"}"}, {"click", "{\"x\":100,\"y\":120}"}, {"click", "{\"text\":\"Row 3\",\"double_click\":true}"},
            {"type", "{\"text\":\"abc\",\"target\":{\"hint\":\"Name\"}}"}, {"type", "{\"text\":\"abc\"}"},
            {"scroll", "{}"}, {"scroll", "{\"until_text\":\"Row 90\"}"}, {"scroll", "{\"x1\":100,\"y1\":400,\"x2\":100,\"y2\":200}"},
            {"read_list", "{}"}, {"key", "{\"key\":\"dpad_down\"}"}, {"pinch", "{\"scale\":2,\"center_x\":160,\"center_y\":235}"},
            {"drag", "{\"x1\":100,\"y1\":400,\"x2\":100,\"y2\":200}"}, {"drag", "{\"x1\":100,\"y1\":400,\"x2\":100,\"y2\":200,\"hold_ms\":600}"},
            {"global_action", "{\"action\":\"recents\"}"},
            {"global_action", "{\"action\":\"notifications\"}"}};

    private Bridge bridge;

    @Before
    public void installedSetUpAndLive() {
        TestApp.reset();
        A11y.reset();
        SlowApps.reset();
        TestApp.prefs().edit().putBoolean(Prefs.KEY_SETUP_COMPLETED, true).putBoolean(Prefs.KEY_SENSITIVE_GUARD, true)
                .putString(Prefs.KEY_GUARD_APPS, VAULT).commit();
        bridge = new Bridge(new Transcript());
        SlowApps.startClock();
    }

    @After
    public void clockStands() {
        SlowApps.stopClock();
        BridgeState.update(bs -> bs.mcpUrl = "");
    }

    private static A11y live(A11y a) {
        ReflectionHelpers.setStaticField(PhoneAccessibilityService.class, "instance", a.service);
        return a;
    }

    private static Node page(String pkg) {
        Node list = Node.of(pkg, "android.widget.ListView", 0, 50, 320, 450).scroll();
        for (int i = 0; i < 8; i++) {
            list.add(Node.of(pkg, "android.widget.Button", 0, 50 + 50 * i, 320, 100 + 50 * i).text("Row " + i).click());
        }
        return Node.of(pkg, "android.widget.FrameLayout", 0, 0, 320, 470)
                .add(Node.of(pkg, "android.widget.EditText", 0, 0, 320, 50).hint("Name").edit().focus()).add(list);
    }

    private JSONObject call(String action, String params) throws Exception {
        long at = SystemClock.uptimeMillis();
        JSONObject r = ReflectionHelpers.callInstanceMethod(bridge.service.rpc, "dispatch",
                ClassParameter.from(String.class, action), ClassParameter.from(JSONObject.class, new JSONObject(params)),
                ClassParameter.from(long.class, at + BUDGET_MS), ClassParameter.from(String.class, "Claude"),
                ClassParameter.from(long.class, 30_000L));
        String what = action + " " + params + " -> " + r;
        long took = SystemClock.uptimeMillis() - at;
        assertTrue(what + " took " + took, took < LATEST_MS);
        assertFalse(what, ReflectionHelpers.<InputLocks>getStaticField(RpcDispatcher.class, "inputLocks").isBusy());
        JSONArray journal = ReflectionHelpers.callStaticMethod(RpcDispatcher.class, "journalJson",
                ClassParameter.from(String.class, ""));
        for (int i = 0; i < journal.length(); i++) {
            assertFalse(what, "in_flight".equals(journal.getJSONObject(i).getString("outcome")));
        }
        assertFalse(what, "internal_error".equals(r.optString("error_code")));
        return r;
    }

    /** Whether the app hangs from its first moment, or its name is known from before. */
    private A11y hanging(boolean known) {
        SlowApps.takes(APP, 0);
        A11y a = live(new A11y());
        a.app("App", page(APP));
        if (known) a.service.sensitiveOnScreen();
        SlowApps.takes(APP, SlowApps.NEVER);
        return a;
    }

    @Test
    public void anAppThatNeverAnswersEndsEveryCallInTime() throws Exception {
        for (boolean known : new boolean[] {false, true}) {
            for (String[] c : READS) {
                hanging(known);
                JSONObject r = call(c[0], c[1]);
                if ("wait".equals(c[0])) {
                    assertFalse(r.toString(), r.getBoolean("matched"));
                    assertTrue("no second question once the time is over " + r, r.getLong("waited_ms") < 9000);
                    assertTrue(r.toString(), r.getBoolean("app_slow"));
                } else {
                    assertEquals(c[0] + r, "app_slow", r.optString("error_code"));
                    assertFalse(c[0] + r, r.has("outcome"));
                }
            }
            for (String[] c : INPUTS) {
                hanging(known);
                JSONObject r = call(c[0], c[1]);
                assertEquals(c[0] + c[1] + r, "app_slow", r.optString("error_code"));
                assertEquals(c[0] + c[1] + r, BridgeException.NOT_SENT, r.getString("outcome"));
                assertEquals(c[0] + c[1] + r, 0, SlowApps.inputs());
                SlowApps.takes(APP, 0);
                r = call("click", "{\"text\":\"Row 3\"}");
                assertEquals(c[0] + c[1] + r, BridgeException.SENT, r.getString("outcome"));
                SlowApps.inputs();
            }
        }
    }

    /** Before a picture is saved the screen is looked at. What an app that hangs there cut off can be repeated. */
    @Test
    public void aCopyThatAnAppCutOffCanBeRepeatedUnderItsId() throws Exception {
        FakeGallery gallery = FakeGallery.install();
        try {
            A11y a = hanging(false);
            String shot = a.service.images.put("", new byte[] {(byte) 0xff, (byte) 0xd8, 1, (byte) 0xff, (byte) 0xd9}, 1000L);
            String copy = "{\"action\":\"copy\",\"source\":\"" + shot + "\",\"destination\":\"gallery\",\"operation_id\":\"k1\"}";
            JSONObject r = call("files", copy);
            assertEquals(r.toString(), "app_slow", r.optString("error_code"));
            SlowApps.takes(APP, 0);
            r = call("files", copy);
            assertEquals(r.toString(), BridgeException.SENT, r.optString("outcome"));
            assertTrue(r.toString(), call("files", copy).getBoolean("replayed"));
            assertEquals(1, gallery.inserts.size());
        } finally {
            GallerySave.setStoreForTest(null);
        }
    }

    /** Several threads read a long list. When the app hangs over it, now or halfway, the call ends as any other. */
    @Test
    public void aLongListThatHangsEndsEveryCallInTime() throws Exception {
        for (int questions : new int[] {0, 40, 130}) {
            for (String[] c : new String[][] {{"get_tree", "{}"}, {"find", "{\"text\":\"Row 140\"}"}, {"screenshot", "{}"},
                    {"click", "{\"text\":\"Row 140\"}"}, {"scroll", "{}"}, {"read_list", "{}"}}) {
                SlowApps.reset();
                Node list = Node.of(APP, "android.widget.ListView", 0, 0, 320, 450).scroll();
                for (int i = 0; i < 150; i++) list.add(Node.of(APP, "android.widget.Button", 0, 3 * i, 320, 3 * i + 3).text("Row " + i).click());
                live(new A11y()).app("App", Node.of(APP, "android.widget.FrameLayout", 0, 0, 320, 470).add(list));
                SlowApps.hangsAfter(APP, questions);
                JSONObject r = call(c[0], c[1]);
                String slow = Diagnostics.report(bridge.service, BridgeState.get());
                if (questions == 0) assertTrue(c[0] + slow, slow.contains(c[0] + " · 5") && slow.contains("(longest answer 5"));
                assertTrue(questions + c[0] + r, "app_slow".equals(r.optString("error_code")) || BridgeException.SENT.equals(r.opt("outcome")));
            }
        }
    }

    /** A page of a browser that goes on below its edge. */
    private static Node webPage() {
        Node page = Node.of(APP, "android.webkit.WebView", 0, 0, 320, 470).scroll();
        page.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "rootWebArea");
        for (int id : new int[] {android.R.id.accessibilityActionScrollDown, android.R.id.accessibilityActionPageDown}) {
            page.info.addAction(new AccessibilityAction(id, null));
        }
        for (int i = 0; i < 20; i++) {
            Node row = Node.of(APP, "android.widget.TextView", 0, Math.min(470, 47 * i), 320, Math.min(470, 47 * i + 47)).text("Row " + i);
            row.info.setVisibleToUser(i < 10);
            page.add(row);
        }
        return Node.of(APP, "android.widget.FrameLayout", 0, 0, 320, 470).add(page);
    }

    /** A web page is watched after a scroll and scrolled on. A slow one is not, and one that hangs then was scrolled. */
    @Test
    @Config(qualifiers = "xxhdpi")
    public void aSlowWebPageIsScrolledOnce() throws Exception {
        live(new A11y()).app("Browser", webPage());
        SlowApps.takes(APP, 300);
        SlowApps.asked(APP);
        JSONObject r = call("scroll", "{\"return_tree\":false}");
        assertEquals(r.toString(), BridgeException.SENT, r.getString("outcome"));
        assertEquals(1, SlowApps.inputs());
        int asked = SlowApps.asked(APP);
        assertTrue("asks " + asked, asked < 15);

        for (String tree : new String[] {"{\"return_tree\":false}", "{}"}) {
            SlowApps.takes(APP, 0);
            live(new A11y()).app("Browser", webPage());
            SlowApps.hangsAfterInput(APP);
            r = call("scroll", tree);
            assertEquals(r.toString(), BridgeException.SENT, r.getString("outcome"));
            assertEquals(r.toString(), 1, SlowApps.inputs());
            SlowApps.hangsAfterInput(null);
        }
    }

    /** What went out is sent, whatever the app does afterwards: a client that repeats it does it twice. */
    @Test
    public void anInputBeforeTheAppHungStaysSent() throws Exception {
        for (String[] c : INPUTS) {
            if ("global_action".equals(c[0]) || "key".equals(c[0])) continue; // no input the app gets
            live(new A11y()).app("App", page(APP));
            SlowApps.takes(APP, 0);
            SlowApps.hangsAfterInput(APP);
            JSONObject r = call(c[0], c[1]);
            // A drag that holds first consists of two gestures.
            int inputs = SlowApps.inputs();
            assertTrue(c[0] + c[1] + r + inputs, inputs == 1 || "drag".equals(c[0]) && inputs == 2);
            assertEquals(c[0] + c[1] + r, BridgeException.SENT, r.getString("outcome"));
            assertFalse(c[0] + c[1] + r, r.has("screen"));
            if ("read_list".equals(c[0])) {
                assertEquals(r.toString(), 8, r.getInt("count"));
                assertEquals(r.toString(), "app_slow", r.getString("stopped_by"));
            } else {
                assertEquals(c[0] + c[1] + r, "app_slow", r.getString("screen_unread"));
            }
            if ("type".equals(c[0])) assertTrue(r.toString(), r.isNull("value_matches"));
            if (c[1].contains("until_text")) {
                assertFalse(r.toString(), r.getBoolean("found"));
                assertEquals(r.toString(), "app_slow", r.getString("stopped_by"));
            }
        }
    }

    /** The five that an app gets, and that go on asking after it. */
    private static final String[][] TOUCHES = {
            {"click", "{\"text\":\"Row 3\"}"}, {"click", "{\"x\":100,\"y\":120}"}, {"type", "{\"text\":\"abc\",\"target\":{\"hint\":\"Name\"}}"},
            {"scroll", "{}"}, {"global_action", "{\"action\":\"recents\"}"}};

    /**
     * An input that opens a screen of the app, which hangs while that comes up: nobody knows whose window that is.
     * The guard cannot ask, and the answer of the input is there all the same.
     */
    @Test
    public void whatAnInputOpensMayHangBeforeItSaysItsName() throws Exception {
        for (String kind : new String[] {"a new screen", "a window without content", "slow, with a new screen"}) {
            for (String[] c : TOUCHES) {
                SlowApps.reset();
                A11y a = live(new A11y());
                a.app("App", page(APP));
                a.service.sensitiveOnScreen();
                Runnable opens = () -> {
                    a.window(APPLICATION, "New", new Rect(0, 0, 320, 470), kind.startsWith("a window") ? null : page(APP));
                    SlowApps.takes(APP, kind.startsWith("slow") ? 3000 : SlowApps.NEVER);
                };
                if ("global_action".equals(c[0])) SlowApps.onGlobalAction(opens);
                else SlowApps.onInput(opens);
                JSONObject r = call(c[0], c[1]);
                assertEquals(kind + c[0] + c[1] + r, BridgeException.SENT, r.getString("outcome"));
                assertEquals(kind + c[0] + c[1] + r, "app_slow", r.getString("screen_unread"));
                JSONArray journal = ReflectionHelpers.callStaticMethod(RpcDispatcher.class, "journalJson",
                ClassParameter.from(String.class, ""));
                assertEquals(kind + c[0], BridgeException.SENT, journal.getJSONObject(journal.length() - 1).getString("outcome"));
            }
        }
    }

    /** An app that starts its screen again for its new size may hang over it: the divider has moved all the same. */
    @Test
    public void aDragOfTheDividerIsSentWhenAnAppHangsOverItsNewSize() throws Exception {
        A11y a = new A11y();
        a.window(AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER, "Divider", new Rect(0, 232, 320, 238), null); // topmost
        beside(a, OTHER);
        SlowApps.onInput(() -> {
            a.window(APPLICATION, "New", new Rect(0, 300, 320, 470), half(OTHER, 300, 470));
            SlowApps.takes(OTHER, SlowApps.NEVER);
        });
        JSONObject r = call("drag", "{\"x1\":160,\"y1\":235,\"x2\":160,\"y2\":300,\"hold_ms\":0,\"duration_ms\":600}");
        assertEquals(r.toString(), BridgeException.SENT, r.getString("outcome"));
        assertFalse(r.toString(), r.has("error_code"));
    }

    /** The same for a read beside a window that shows nothing yet. */
    @Test
    public void aReadBesideAWindowWithoutANameEnds() throws Exception {
        for (String[] c : READS) {
            SlowApps.reset();
            A11y a = live(new A11y());
            a.app("App", page(APP));
            a.window(AccessibilityWindowInfo.TYPE_SYSTEM, "New", new Rect(0, 460, 320, 470), null);
            a.service.sensitiveOnScreen();
            SlowApps.takes(APP, SlowApps.NEVER);
            JSONObject r = call(c[0], c[1]);
            if ("wait".equals(c[0])) assertTrue(r.toString(), r.getBoolean("app_slow"));
            else assertEquals(c[0] + r, "app_slow", r.optString("error_code"));
        }
    }

    /** Another service's menu over the screen: whose it is, is asked before anything else. */
    @Test
    public void anOverlayOfAnotherServiceThatHangsEndsTheCall() throws Exception {
        for (String[] c : new String[][] {{"get_tree", "{}"}, {"find", "{\"text\":\"Row 3\"}"}, {"click", "{\"text\":\"Row 3\"}"},
                {"global_action", "{\"action\":\"home\",\"return_tree\":false,\"settle\":\"none\"}"}}) {
            SlowApps.reset();
            A11y a = live(new A11y());
            a.window(AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY, "Menu", new Rect(280, 200, 320, 240),
                    Node.of(OTHER, "android.widget.FrameLayout", 280, 200, 320, 240));
            a.app("App", page(APP));
            SlowApps.takes(OTHER, SlowApps.NEVER);
            JSONObject r = call(c[0], c[1]);
            if ("global_action".equals(c[0])) {
                assertEquals("home waits for no app " + r, BridgeException.SENT, r.getString("outcome"));
                continue;
            }
            assertEquals(c[0] + r, "app_slow", r.optString("error_code"));
            assertEquals(c[0] + r, "click".equals(c[0]) ? BridgeException.NOT_SENT : "", r.optString("outcome"));
            assertEquals(0, SlowApps.inputs());
        }
    }

    private static void install(String pkg, long updated, String... fields) {
        PackageInfo info = new PackageInfo();
        info.packageName = pkg;
        info.lastUpdateTime = updated;
        info.applicationInfo = new ApplicationInfo();
        info.applicationInfo.packageName = pkg;
        shadowOf(TestApp.app().getPackageManager()).installPackage(info);
        Resources own = TestApp.app().getResources();
        ReflectionHelpers.<Map<String, Resources>>getStaticField(ShadowPackageManager.class, "resources")
                .put(pkg, new Resources(own.getAssets(), own.getDisplayMetrics(), own.getConfiguration()) {
                    @Override public int getIdentifier(String name, String type, String of) {
                        for (String f : fields) if (name.equals(pkg + ":id/" + f)) return 0x7f0a0001;
                        return 0;
                    }
                });
    }

    private static Node half(String pkg, int top, int bottom) {
        Node list = Node.of(pkg, "android.widget.ListView", 0, top + 40, 320, bottom).scroll();
        list.info.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD);
        for (int i = 0; top + 80 + 40 * i <= bottom; i++) {
            list.add(Node.of(pkg, "android.widget.Button", 0, top + 40 + 40 * i, 320, top + 80 + 40 * i).text("Row " + i).click());
        }
        return Node.of(pkg, "android.widget.FrameLayout", 0, top, 320, bottom)
                .add(Node.of(pkg, "android.widget.EditText", 0, top, 320, top + 40).hint("Name").edit().focus()).add(list);
    }

    /** With half of the screen each, and DroidPod's own address known. @return the window of APP */
    private int beside(A11y a, String other) {
        live(a);
        AccessibilityWindowInfo own = a.app("App", half(APP, 0, 235));
        shadowOf(own).setBoundsInScreen(new Rect(0, 0, 320, 235));
        a.window(APPLICATION, "Other", new Rect(0, 235, 320, 470), half(other, 235, 470));
        a.service.sensitiveOnScreen();
        BridgeState.update(bs -> bs.mcpUrl = "https://droidpod.tail1.ts.net/mcp");
        SlowApps.asked(other);
        return own.getId();
    }

    private static final String[][] IN_ITS_WINDOW = {{"click", "\"text\":\"Row 1\""}, {"click", "\"x\":100,\"y\":120"},
            {"type", "\"text\":\"abc\",\"target\":{\"hint\":\"Name\"}"}, {"scroll", "\"direction\":\"down\""}, {"read_list", "\"max_scrolls\":1"}};

    /** The look for DroidPod's own pages is for browsers. An app that can show none is not waited for beside another one. */
    @Test
    public void anAppThatHangsIsNoMatterToAnInputBesideIt() throws Exception {
        install(OTHER, 1);
        for (String[] c : IN_ITS_WINDOW) {
            SlowApps.reset();
            int own = beside(new A11y(), OTHER);
            SlowApps.takes(OTHER, SlowApps.NEVER);
            JSONObject r = call(c[0], "{\"window\":" + own + "," + c[1] + "}");
            assertEquals(c[0] + c[1] + r, BridgeException.SENT, r.optString("outcome"));
            assertFalse(c[0] + c[1] + r, r.has("screen_unread"));
            assertEquals(c[0] + c[1], 0, SlowApps.asked(OTHER));
        }
    }

    /**
     * Over an app that hangs Android asks whether to close it, and lists no app as long as it does. Whose window is
     * whose is known afterwards as before, however the client names its own.
     */
    @Test
    public void theOtherHalfIsServedAfterAndroidAskedAboutTheAppThatHangs() throws Exception {
        install(OTHER, 1);
        for (String[] c : IN_ITS_WINDOW) {
            for (String name : new String[] {null, "\"" + APP + "\"", "\"top\""}) {
                SlowApps.reset();
                A11y a = new A11y();
                String window = name == null ? "" + beside(a, OTHER) : name + (beside(a, OTHER) > 0 ? "" : "?");
                String params = "{\"window\":" + window + "," + c[1] + "}";
                List<AccessibilityWindowInfo> apps = new ArrayList<>(a.service.getWindows());
                SlowApps.takes(OTHER, SlowApps.NEVER);
                a.clear().window(AccessibilityWindowInfo.TYPE_SYSTEM, "Other isn't responding", new Rect(20, 180, 300, 300),
                        Node.of("android", "android.widget.FrameLayout", 20, 180, 300, 300));
                JSONObject r = call(c[0], params);
                assertEquals(c[0] + params + r, "window_not_found", r.optString("error_code"));
                shadowOf(a.service).setWindows(apps);
                long at = SystemClock.uptimeMillis();
                r = call(c[0], params);
                assertEquals(c[0] + params + r, BridgeException.SENT, r.optString("outcome"));
                assertTrue(c[0] + params, SystemClock.uptimeMillis() - at < 4000);
                assertEquals(c[0] + params, 0, SlowApps.asked(OTHER));
            }
        }
    }

    /** One that may be a browser at DroidPod's address does end them, and at once when it stops answering in between. */
    @Test
    public void aBrowserThatHangsBesideItEndsTheInput() throws Exception {
        String[][] kinds = {{"unknown"}, {"field"}, {"browser"}};
        for (String[] kind : kinds) {
            String pkg = "com.example." + kind[0];
            if ("field".equals(kind[0])) install(pkg, 1, "url_bar");
            if ("browser".equals(kind[0])) {
                install(pkg, 1);
                ComponentName main = new ComponentName(pkg, pkg + ".Main");
                shadowOf(TestApp.app().getPackageManager()).addActivityIfNotPresent(main);
                IntentFilter links = new IntentFilter(Intent.ACTION_VIEW);
                links.addCategory(Intent.CATEGORY_BROWSABLE);
                links.addDataScheme("http");
                shadowOf(TestApp.app().getPackageManager()).addIntentFilterForActivity(main, links);
            }
            for (int answers : new int[] {0, 1}) {
                SlowApps.reset();
                int own = beside(new A11y(), pkg);
                SlowApps.hangsAfter(pkg, answers);
                long at = SystemClock.uptimeMillis();
                JSONObject r = call("click", "{\"window\":" + own + ",\"text\":\"Row 1\"}");
                assertEquals(kind[0] + answers + r, "app_slow", r.optString("error_code"));
                assertEquals(kind[0] + answers + r, BridgeException.NOT_SENT, r.getString("outcome"));
                assertTrue(kind[0] + answers, SystemClock.uptimeMillis() - at < 6000);
            }
        }
    }

    @Test
    public void anUpdateThatBringsAnAddressFieldIsNoticed() throws Exception {
        String pkg = "com.example.updated";
        Node page = page(pkg);
        page.add(Node.of(pkg, "android.widget.EditText", 0, 0, 320, 20).id(pkg + ":id/url_bar").text("droidpod.tail1.ts.net"));
        install(pkg, 1);
        A11y a = new A11y();
        beside(a, pkg);
        a.window(APPLICATION, "Other", new Rect(0, 235, 320, 470), page);
        a.service.guardScreen(true);
        install(pkg, 2, "url_bar");
        try {
            a.service.guardScreen(true);
            throw new AssertionError("the address is there to see now");
        } catch (BridgeException e) {
            assertEquals("protected_ui", e.code);
        }
    }

    private String sameWindow(String window, String... others) throws Exception {
        JSONObject p = new JSONObject().put("others", new JSONArray(java.util.Arrays.asList(others)));
        if (window != null) p.put("window", window);
        long at = SystemClock.uptimeMillis();
        JSONObject r = call("same_window", p.toString());
        return r.optString(window == null ? "gone" : "same", r.optString("error_code")) + (SystemClock.uptimeMillis() - at < 1000 ? "" : " late");
    }

    /** tsfunnel asks before every call where the windows of the other clients are. Their apps are not waited for. */
    @Test
    public void whereTheOthersAreIsKnownWhileTheirAppHangs() throws Exception {
        beside(new A11y(), OTHER);
        SlowApps.takes(OTHER, SlowApps.NEVER);
        assertEquals("[false]", sameWindow(APP, OTHER));
        assertEquals("its place tells, for every call", 0, SlowApps.asked(OTHER));
        assertEquals("[false]", sameWindow(null, OTHER));
        // Both have the same half: that it does not answer is no reason to let another client in.
        A11y a = live(new A11y());
        SlowApps.takes(OTHER, 0);
        a.window(APPLICATION, "Dialog", new Rect(20, 100, 300, 300), half(OTHER, 100, 300));
        a.app("App", page(APP));
        a.service.sensitiveOnScreen();
        SlowApps.takes(OTHER, SlowApps.NEVER);
        assertEquals("[true]", sameWindow(APP, OTHER));
        // The client's own app is waited for as ever, and it is told what is wrong.
        beside(new A11y(), OTHER);
        assertEquals("app_slow late", sameWindow(OTHER, APP));
    }

    /** What opens another app needs to know what is there first. It says so in time, and home comes before it. */
    @Test
    public void anAppIsOpenedOnceTheOneThatHangsIsLeft() throws Exception {
        android.content.ComponentName main = new android.content.ComponentName(OTHER, OTHER + ".Main");
        org.robolectric.shadows.ShadowPackageManager packages = shadowOf(TestApp.app().getPackageManager());
        packages.addActivityIfNotPresent(main);
        android.content.IntentFilter launcher = new android.content.IntentFilter(android.content.Intent.ACTION_MAIN);
        launcher.addCategory(android.content.Intent.CATEGORY_LAUNCHER);
        packages.addIntentFilterForActivity(main, launcher);
        for (boolean known : new boolean[] {false, true}) {
            hanging(known);
            shadowOf(TestApp.app()).clearNextStartedActivities();
            for (String[] c : new String[][] {{"open_app", "{\"app\":\"" + OTHER + "\",\"timeout_ms\":1000}"},
                    {"open_url", "{\"url\":\"https://example.com/\"}"}}) {
                JSONObject r = call(c[0], c[1]);
                assertEquals(c[0] + r, "app_slow", r.getString("error_code"));
                assertEquals(c[0] + r, BridgeException.NOT_SENT, r.getString("outcome"));
                assertEquals(null, shadowOf(TestApp.app()).getNextStartedActivity());
            }
        }
        A11y a = hanging(false);
        SlowApps.takes(OTHER, 0);
        SlowApps.onGlobalAction(() -> a.clear().app("Other", page(OTHER)));
        call("global_action", "{\"action\":\"home\"}");
        JSONObject r = call("open_app", "{\"app\":\"" + OTHER + "\",\"timeout_ms\":1000}");
        assertEquals(r.toString(), BridgeException.SENT, r.getString("outcome"));
    }

    @Test
    public void withoutATreeNothingIsMissing() throws Exception {
        live(new A11y()).app("App", page(APP));
        SlowApps.hangsAfterInput(APP);
        JSONObject r = call("click", "{\"text\":\"Row 3\",\"return_tree\":false}");
        assertEquals(r.toString(), BridgeException.SENT, r.getString("outcome"));
        assertFalse(r.toString(), r.has("screen_unread"));
    }

    /** A hanging app is exactly when an agent needs these two. */
    @Test
    public void homeAndBackGoOutWhileAnAppHangs() throws Exception {
        for (boolean known : new boolean[] {false, true}) {
            for (String way : new String[] {"home", "back", "lock", "dismiss_notifications"}) {
                A11y a = hanging(known);
                JSONObject r = call("global_action", "{\"action\":\"" + way + "\",\"return_tree\":false,\"settle\":\"none\"}");
                assertEquals(way + r, BridgeException.SENT, r.getString("outcome"));
                assertEquals(way, 1, shadowOf(a.service).getGlobalActionsPerformed().size());
            }
        }
        // The screen it led to is there to read: the app that hangs is not on it.
        A11y a = hanging(false);
        SlowApps.takes(OTHER, 0);
        SlowApps.onGlobalAction(() -> a.clear().app("Other", page(OTHER)));
        JSONObject r = call("global_action", "{\"action\":\"home\"}");
        assertEquals(r.toString(), OTHER, r.getJSONObject("screen").getString("package"));
    }

    /** tsfunnel is told which app lies where when the call is over: that must not make the answer to home wait after all. */
    @Test
    public void whatIsToldAfterTheCallWaitsForNoApp() throws Exception {
        for (boolean known : new boolean[] {false, true}) {
            A11y a = hanging(known);
            a.window(APPLICATION, "Other", new Rect(0, 235, 320, 470), page(OTHER));
            long at = SystemClock.uptimeMillis();
            String apps = a.service.appsAfter();
            assertTrue(apps, SystemClock.uptimeMillis() - at < 1000);
            assertTrue(apps, apps.contains("," + OTHER + ",0,235,"));
            assertEquals(apps, known, apps.contains(APP));
            assertEquals("one entry each: " + apps, 2, apps.split(";").length);
        }
    }

    /** From wherever on the app hangs: a wait that has seen what it waits for says so, and one that has not does not deny it. */
    @Test
    public void aWaitSaysWhatItSawBeforeTheAppHung() throws Exception {
        String wait = "{\"text\":\"Row 3\",\"timeout_ms\":3000,\"settle\":\"none\"}";
        live(new A11y()).app("App", page(APP));
        SlowApps.asked(APP);
        assertTrue(call("wait", wait).has("screen"));
        int all = SlowApps.asked(APP), unread = 0;
        for (int n = 1; n < all; n++) {
            live(new A11y()).app("App", page(APP));
            SlowApps.hangsAfter(APP, n);
            JSONObject r = call("wait", wait);
            if (!r.getBoolean("matched")) assertTrue(n + ": " + r, r.getBoolean("app_slow"));
            else if (!r.has("screen")) assertEquals(n + ": " + r, "app_slow", r.getString("screen_unread"));
            if (r.has("screen_unread")) unread++;
        }
        assertTrue("it hung while the screen was read for the answer", unread > 0);
    }

    /** Where else the text could be is only a hint: an app that hangs by then does not take the answer away. */
    @Test
    public void aSearchThatIsOverStandsWithoutTheHint() throws Exception {
        String find = "{\"text\":\"Nowhere\",\"settle\":\"none\"}";
        int all = 0;
        // How many questions there are depends a little on how busy the machine is, and on whether the code ran before.
        int hung = 0, was = -1;
        for (int left = 0, tries = 0; left < 6; left += left > 0 || all == was || ++tries == 10 ? 1 : 0) {
            was = all;
            Node page = page(APP), list = page.kids().get(1);
            for (int i = 8; i < 12; i++) list.add(Node.of(APP, "android.widget.Button", 0, 50 * i, 320, 50 + 50 * i).text("Row " + i).invisible());
            live(new A11y()).app("App", page);
            SlowApps.asked(APP);
            if (left > 0) SlowApps.hangsAfter(APP, all - left);
            long began = SystemClock.uptimeMillis();
            JSONObject r = call("find", find);
            if (left == 0) all = SlowApps.asked(APP);
            else if (SystemClock.uptimeMillis() - began >= SlowApps.NEVER) hung++;
            assertEquals(left + " of " + all + ": " + r, 0, r.optInt("count", -1));
            assertFalse(left + ": " + r, r.has("error_code") || r.has("hint"));
        }
        assertTrue("it did hang", hung > 1);
    }

    /** The status is asked for just when an app hangs: it waits for none, and what it cannot know it does not guess. */
    @Test
    public void theStatusWaitsForNoAppAndDoesNotGuess() throws Exception {
        for (boolean known : new boolean[] {false, true}) {
            for (String pkg : new String[] {VAULT, APP}) {
                SlowApps.takes(pkg, 0);
                SlowApps.takes("com.android.systemui", 0);
                A11y a = live(new A11y());
                a.app("Other", page(OTHER));
                a.service.sensitiveOnScreen(); // the app that was in front until now
                a.clear().app("Private chat", page(pkg));
                a.window(AccessibilityWindowInfo.TYPE_SYSTEM, "Status bar", new Rect(0, 0, 320, 20),
                        Node.of("com.android.systemui", "android.widget.FrameLayout", 0, 0, 320, 20));
                if (known) a.service.sensitiveOnScreen();
                SlowApps.takes(pkg, SlowApps.NEVER);
                long at = SystemClock.uptimeMillis();
                JSONObject r = call("status", "{}");
                assertTrue(r.toString(), SystemClock.uptimeMillis() - at < 1000);
                JSONObject app = null, bar = null;
                for (int i = 0; i < r.getJSONArray("windows").length(); i++) {
                    JSONObject w = r.getJSONArray("windows").getJSONObject(i);
                    if ("app".equals(w.getString("type"))) app = w;
                    else bar = w;
                }
                assertEquals("com.android.systemui", bar.getString("package"));
                if (known) {
                    assertEquals(pkg, r.getString("foreground_package"));
                    assertEquals(pkg.equals(VAULT), r.getBoolean("sensitive_app_active"));
                    assertFalse(r.toString(), r.has("windows_not_answering"));
                    continue;
                }
                assertTrue(r.toString(), r.isNull("foreground_package") && r.isNull("sensitive_app_active")
                        && r.has("foreground_package") && r.has("sensitive_app_active"));
                assertEquals("[" + app.getInt("id") + "]", r.getJSONArray("windows_not_answering").toString());
                assertFalse("it may be a protected app's", app.has("title") || app.has("package"));
            }
        }
        // More windows than there are threads to ask for their names, and the one that hangs is asked first.
        A11y many = hanging(false);
        for (int i = 1; i <= 6; i++) many.window(APPLICATION, "Part " + i, new Rect(0, 40 * i, 320, 40 + 40 * i), page("com.example.part" + i));
        JSONObject all = call("status", "{}");
        assertEquals(all.toString(), 1, all.getJSONArray("windows_not_answering").length());
        for (int i = 1; i <= 6; i++) assertTrue(all.toString(), all.toString().contains("com.example.part" + i));
        SlowApps.reset(); // each of those still kept a thread waiting
        // The protected app was in front until now, and may still be.
        A11y a = live(new A11y());
        a.app("Vault", page(VAULT));
        assertEquals(VAULT, a.service.sensitiveOnScreen());
        a.clear().app("App", page(APP));
        SlowApps.takes(APP, SlowApps.NEVER);
        assertTrue(call("status", "{}").isNull("sensitive_app_active"));
        a.window(APPLICATION, "Vault", new Rect(0, 235, 320, 470), page(VAULT));
        assertTrue(call("status", "{}").getBoolean("sensitive_app_active"));
        // Without the guard there is nothing to be protected.
        TestApp.prefs().edit().putBoolean(Prefs.KEY_SENSITIVE_GUARD, false).commit();
        hanging(false);
        JSONObject r = call("status", "{}");
        assertFalse(r.toString(), r.getBoolean("sensitive_app_active"));
        assertTrue(r.toString(), r.isNull("foreground_package"));
    }

    /** A list with more in it than there is time for: what was not read is not said to be read. */
    @Test
    public void aListSaysThatRowsAreMissing() throws Exception {
        for (long ms : new long[] {0, 1000}) {
            Node list = Node.of(APP, "android.widget.ListView", 0, 0, 320, 470).scroll();
            for (int i = 0; i < 12; i++) {
                list.add(Node.of(APP, "android.widget.TextView", 0, 30 * i, 320, 30 + 30 * i).text("Row " + i).id(APP + ":id/row"));
            }
            live(new A11y()).app("App", list);
            SlowApps.hasLongTexts(APP); // asked for one by one
            SlowApps.takes(APP, ms);
            JSONObject r = call("read_list", "{\"item_res_id\":\"row\",\"max_scrolls\":0}");
            assertEquals(r.toString(), ms > 0, r.optBoolean("app_slow"));
            assertTrue(r.toString(), r.getBoolean("truncated"));
            assertEquals(r.toString(), ms > 0, r.getInt("count") < 12);
        }
    }

    /** With half of the screen each: the protected one never answers, the other one does. */
    @Test
    public void aProtectedAppThatHangsBesideAnotherIsStillProtected() throws Exception {
        for (boolean known : new boolean[] {false, true}) {
            for (String[] c : READS) refusedBeside(known, c);
            for (String[] c : INPUTS) refusedBeside(known, c);
        }
    }

    private void refusedBeside(boolean known, String[] c) throws Exception {
        A11y a = live(new A11y());
        a.app("App", page(APP));
        a.window(APPLICATION, "Vault", new Rect(0, 235, 320, 470), page(VAULT));
        SlowApps.takes(VAULT, 0);
        if (known) a.service.sensitiveOnScreen();
        SlowApps.takes(VAULT, SlowApps.NEVER);
        JSONObject r = call(c[0], c[1]);
        if (!known && "wait".equals(c[0])) assertTrue(r.toString(), r.getBoolean("app_slow"));
        else assertEquals(c[0] + c[1] + r, known ? "blocked_app" : "app_slow", r.optString("error_code"));
        assertFalse(c[0] + r, r.has("screen"));
        assertEquals(c[0] + r, 0, SlowApps.inputs());
        assertFalse(c[0] + r, r.toString().contains("Row"));
    }

    @Test
    public void backIsRefusedWhenTheAppThatHangsMayBeProtected() throws Exception {
        String back = "{\"action\":\"back\",\"return_tree\":false,\"settle\":\"none\"}";
        A11y a = live(new A11y());
        a.app("App", page(APP));
        a.window(APPLICATION, "Vault", new Rect(0, 235, 320, 470), page(VAULT));
        a.service.sensitiveOnScreen();
        SlowApps.takes(VAULT, SlowApps.NEVER);
        assertEquals("its name is known", "blocked_app", call("global_action", back).optString("error_code"));

        a = live(new A11y());
        a.app("Vault", page(VAULT));
        ReflectionHelpers.setStaticField(PhoneAccessibilityService.class, "lastPackage", VAULT);
        assertEquals("Android said that it came up", "blocked_app", call("global_action", back).optString("error_code"));
        assertEquals(0, shadowOf(a.service).getGlobalActionsPerformed().size());
        assertEquals("home leaves it", BridgeException.SENT,
                call("global_action", back.replace("back", "home")).getString("outcome"));
    }

    /** A second or two for each question is slow, but no reason to give up at once: today's answers stay possible. */
    @Test
    public void aSlowAppIsReadAsFarAsTheTimeGoes() throws Exception {
        for (long ms : new long[] {20, 300, 2000}) {
            for (String[][] all : new String[][][] {READS, INPUTS}) {
                for (String[] c : all) {
                    if ("ocr".equals(c[0])) continue;
                    live(new A11y()).app("App", page(APP));
                    SlowApps.takes(APP, ms);
                    JSONObject r = call(c[0], c[1]);
                    if (ms <= 300 && all == INPUTS && !"global_action".equals(c[0]) && !"key".equals(c[0])) {
                        assertEquals(ms + c[0] + c[1] + r, BridgeException.SENT, r.getString("outcome"));
                        if (!"read_list".equals(c[0]) && !c[1].contains("until_text")) assertTrue(ms + c[0] + c[1] + r, r.has("screen"));
                    }
                    SlowApps.inputs();
                }
            }
        }
    }

    /** Wherever the app stops answering: nothing sent is not called sent, and what went out is not called not_sent. */
    @Test
    public void theOutcomeIsTrueWhereverTheAppHangs() throws Exception {
        StringBuilder wrong = new StringBuilder();
        for (String[] c : INPUTS) {
            int all = 0;
            for (int n = -1; n <= all; n += n < 0 ? 1 : Math.max(1, all / 8)) {
                A11y a = live(new A11y());
                a.app("App", page(APP));
                SlowApps.takes(APP, 0);
                SlowApps.inputs();
                SlowApps.hangsAfter(APP, n < 0 ? Integer.MAX_VALUE : n);
                JSONObject r = call(c[0], c[1]);
                if (n < 0) all = SlowApps.asked(APP);
                int went = SlowApps.inputs() + shadowOf(a.service).getGlobalActionsPerformed().size();
                String outcome = r.optString("outcome");
                if (went == 0 && BridgeException.SENT.equals(outcome) || went > 0 && BridgeException.NOT_SENT.equals(outcome)) {
                    wrong.append(c[0]).append(c[1]).append(" hangs after ").append(n).append(" of ").append(all)
                            .append(": went ").append(went).append(' ').append(r).append('\n');
                }
            }
        }
        assertEquals("", wrong.toString());
    }
}
