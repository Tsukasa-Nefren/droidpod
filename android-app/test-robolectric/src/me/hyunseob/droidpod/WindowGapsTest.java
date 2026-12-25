package me.hyunseob.droidpod;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.accessibilityservice.AccessibilityService;
import android.content.ComponentName;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.time.Duration;
import java.util.List;
import java.util.Map;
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
import org.robolectric.shadows.ShadowAccessibilityService.GestureDispatch;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.util.ReflectionHelpers;

/**
 * Windows between two states and windows between two apps: a half that is empty while its app changes screens,
 * a window in front without content, a panel that still opens, the divider, the taskbar and the 90:10 split.
 */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class WindowGapsTest {
    private static final int APP = AccessibilityWindowInfo.TYPE_APPLICATION, SYSTEM = AccessibilityWindowInfo.TYPE_SYSTEM;
    private static final String LEFT = "com.example.left", RIGHT = "com.example.right", HOME = "com.example.home";
    private static final String UI = "com.android.systemui";
    private final Rect LEFT_HALF = new Rect(0, 0, 158, 470), RIGHT_HALF = new Rect(162, 0, 320, 470);
    private A11y a;
    private RpcDispatcher rpc;
    private Thread clock;
    /** What the phone does with time, after each step of the clock. */
    private volatile Runnable onTick;

    @Before public void setup() throws Exception {
        TestApp.reset();
        A11y.reset();
        a = new A11y();
        PhoneAccessibilityService.instance = a.service;
        rpc = new RpcDispatcher(a.service);
        ComponentName home = new ComponentName(HOME, HOME + ".Home");
        shadowOf(TestApp.app().getPackageManager()).addActivityIfNotPresent(home);
        IntentFilter main = new IntentFilter(Intent.ACTION_MAIN);
        main.addCategory(Intent.CATEGORY_HOME);
        main.addCategory(Intent.CATEGORY_DEFAULT);
        shadowOf(TestApp.app().getPackageManager()).addIntentFilterForActivity(home, main);
        clock = new Thread(() -> {
            long at = System.nanoTime();
            try {
                while (true) {
                    Thread.sleep(5);
                    long t = System.nanoTime();
                    ShadowSystemClock.advanceBy(Duration.ofNanos(t - at));
                    at = t;
                    Runnable tick = onTick;
                    if (tick != null) tick.run();
                }
            } catch (InterruptedException over) {
            }
        });
        clock.start();
    }

    @After public void stopClock() throws Exception {
        onTick = null;
        clock.interrupt();
        clock.join();
    }

    private static JSONObject args(Object... pairs) throws Exception {
        JSONObject o = new JSONObject();
        for (int i = 0; i < pairs.length; i += 2) o.put((String) pairs[i], pairs[i + 1]);
        return o;
    }

    private JSONObject dispatch(String action, JSONObject params) {
        return rpc.dispatch(action, params, SystemClock.uptimeMillis() + 10_000, "test", 0);
    }

    /** Runs one call and, after ms, what the phone does meanwhile. Gestures are carried out at once. */
    private JSONObject dispatch(String action, JSONObject params, long ms, Runnable meanwhile) throws Exception {
        FutureTask<JSONObject> task = new FutureTask<>(() -> dispatch(action, params));
        long at = System.currentTimeMillis();
        int done = gestures(); // those of earlier calls are over
        new Thread(task, action).start();
        for (boolean ran = false; !task.isDone() && System.currentTimeMillis() - at < 15_000; Thread.sleep(3)) {
            if (!ran && System.currentTimeMillis() - at >= ms) {
                ran = true;
                meanwhile.run();
            }
            if (shadowOf(a.service).getGesturesDispatched().size() > done) {
                GestureDispatch g = shadowOf(a.service).getGesturesDispatched().get(done++);
                g.callback().onCompleted(g.description());
            }
        }
        return task.get(1, TimeUnit.SECONDS);
    }

    private static Node button(String pkg, String text, int left, int top) {
        return Node.of(pkg, "Button", left, top, left + 60, top + 40).text(text).click();
    }

    private AccessibilityWindowInfo window(int type, String pkg, Rect r, Node... kids) {
        return a.window(type, pkg, r, Node.of(pkg, "FrameLayout", r.left, r.top, r.right, r.bottom).add(kids));
    }

    private void divider(int x) {
        window(AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER, UI, new Rect(x, 0, x + 4, 470));
    }

    /** Back on quick settings leads to the notifications, which cover the app as well: one step closes both. */
    @Test public void backSaysWhenTheShadeIsStillOpen() throws Exception {
        for (boolean shade : new boolean[] {true, false}) {
            for (String action : new String[] {"back", "notifications"}) {
                a.clear();
                a.app("Chat", Node.of(LEFT, "FrameLayout", 0, 0, 320, 470).add(button(LEFT, "Reply", 20, 20)));
                if (shade) {
                    Node panel = Node.of(UI, "FrameLayout", 0, 0, 320, 470).add(button(UI, "Clear all", 20, 20));
                    shadowOf(a.service.getWindows().get(0)).setActive(false);
                    shadowOf(a.window(SYSTEM, "Notification shade", new Rect(0, 0, 320, 470), panel)).setActive(true);
                    shadowOf(a.service).setRootInActiveWindow(panel.info);
                }
                JSONObject r = dispatch("global_action", args("action", action));
                assertEquals(r.toString(), "sent", r.optString("outcome"));
                assertEquals(action + ", shade " + shade + ": " + r, shade && "back".equals(action),
                        r.optString("hint").contains("dismiss_notifications"));
            }
        }
    }

    /** Android 11 has no such action, so nobody is sent to it. */
    @Test @Config(sdk = 30) public void backNamesNoActionThisAndroidLacks() throws Exception {
        Node panel = Node.of(UI, "FrameLayout", 0, 0, 320, 470).add(button(UI, "Clear all", 20, 20));
        shadowOf(a.window(SYSTEM, "Notification shade", new Rect(0, 0, 320, 470), panel)).setActive(true);
        shadowOf(a.service).setRootInActiveWindow(panel.info);
        JSONObject r = dispatch("global_action", args("action", "back"));
        assertEquals(r.toString(), "sent", r.optString("outcome"));
        assertFalse(r.toString(), r.has("hint"));
    }

    // ------------------------------------------------ a half that is empty for a moment

    @Test public void aWaitOutlastsAHalfThatIsEmptyBetweenTwoScreens() throws Exception {
        for (Object name : new Object[] {"left", LEFT, args("slot", "left", "package", LEFT)}) {
            a.clear();
            window(APP, RIGHT, RIGHT_HALF, button(RIGHT, "Other", 170, 20));
            divider(158);
            JSONObject r = dispatch("wait", args("text", "Next", "window", name, "return_tree", false), 400,
                    () -> window(APP, LEFT, LEFT_HALF, button(LEFT, "Next", 20, 20)));
            assertTrue(name + ": " + r, r.optBoolean("matched"));
            assertTrue(r.toString(), r.getLong("waited_ms") >= 300);
        }
    }

    @Test public void aWindowThatNeverComesIsReportedWhenTheTimeIsUp() throws Exception {
        window(APP, RIGHT, RIGHT_HALF, button(RIGHT, "Other", 170, 20));
        divider(158);
        JSONObject r = dispatch("wait", args("text", "Next", "window", "left", "timeout_ms", 500));
        assertEquals(r.toString(), "window_not_found", r.optString("error_code"));
        assertTrue(r.toString(), r.getLong("waited_ms") >= 500 && r.has("windows"));
        // That something is gone is not known of a window that is not there.
        assertEquals("window_not_found", dispatch("wait", args("text", "Next", "gone", true, "window", "left",
                "timeout_ms", 200)).optString("error_code"));
        // An id is never given to another window.
        long at = SystemClock.uptimeMillis();
        assertEquals("window_not_found", dispatch("wait", args("text", "Next", "window", args("id", 999),
                "timeout_ms", 5000)).optString("error_code"));
        assertTrue("it waited for an id that is gone", SystemClock.uptimeMillis() - at < 1500);
    }

    /** With a second client the server first asks whose window it is, which must not fail earlier than the wait. */
    @Test public void theComparisonOfTwoClientsWindowsOutlastsItToo() throws Exception {
        window(APP, RIGHT, RIGHT_HALF, button(RIGHT, "Other", 170, 20));
        divider(158);
        JSONObject ask = args("window", args("package", LEFT), "others", new JSONArray().put(args("package", RIGHT)));
        JSONObject r = dispatch("same_window", ask, 300, () -> window(APP, LEFT, LEFT_HALF, button(LEFT, "Next", 20, 20)));
        assertEquals(r.toString(), "[false]", r.optString("same"));
        ask.put("window", args("package", "com.example.gone"));
        assertEquals("window_not_found", dispatch("same_window", ask).optString("error_code"));
    }

    /** Behind a dark or locked screen no app's window is listed, but a script that waits for a notification needs none. */
    @Test public void twoAppsAreTwoWindowsBehindADarkOrLockedScreen() throws Exception {
        for (String app : new String[] {LEFT, RIGHT}) {
            ComponentName main = new ComponentName(app, app + ".Main");
            IntentFilter icon = new IntentFilter(Intent.ACTION_MAIN);
            icon.addCategory(Intent.CATEGORY_LAUNCHER);
            shadowOf(TestApp.app().getPackageManager()).addActivityIfNotPresent(main);
            shadowOf(TestApp.app().getPackageManager()).addIntentFilterForActivity(main, icon);
        }
        android.os.PowerManager power = a.service.getSystemService(android.os.PowerManager.class);
        android.app.KeyguardManager keyguard = a.service.getSystemService(android.app.KeyguardManager.class);
        JSONObject left = args("package", LEFT), right = args("package", RIGHT);
        for (boolean dark : new boolean[] {true, false}) {
            String code = dark ? "screen_off" : "window_not_found";
            shadowOf(power).setIsInteractive(!dark);
            shadowOf(keyguard).setKeyguardLocked(!dark);
            try {
                JSONObject r = dispatch("same_window", args("window", left, "others", new JSONArray().put(right)));
                assertEquals(r.toString(), "[false]", r.optString("same"));
                assertFalse("no window was found", r.has("id"));
                // The same app, a half or a window's id that may be its, and what lies over other apps' windows.
                for (Object other : new Object[] {left, "right", args("id", 7), args("package", "com.example.dialogs")}) {
                    r = dispatch("same_window", args("window", left, "others", new JSONArray().put(right).put(other)));
                    assertEquals(other + ": " + r, code, r.optString("error_code"));
                }
                assertEquals(code, dispatch("same_window", args("window", "left", "others", new JSONArray().put(right))).optString("error_code"));
                assertEquals("nothing to compare: is it there?", code,
                        dispatch("same_window", args("window", left, "others", new JSONArray())).optString("error_code"));
            } finally {
                shadowOf(power).setIsInteractive(true);
                shadowOf(keyguard).setKeyguardLocked(false);
            }
        }
        assertEquals("window_not_found",
                dispatch("same_window", args("window", left, "others", new JSONArray().put(right))).optString("error_code"));
    }

    /** Before a phone_wait the comparison may look for the window as long as the wait would. */
    @Test public void theComparisonBeforeAWaitLooksAsLongAsTheWaitMay() throws Exception {
        window(APP, RIGHT, RIGHT_HALF, button(RIGHT, "Other", 170, 20));
        divider(158);
        JSONObject ask = args("window", args("package", LEFT), "others", new JSONArray().put(args("package", RIGHT)),
                "wait_ms", 6000);
        int[] id = new int[1];
        JSONObject r = dispatch("same_window", ask, 1500,
                () -> id[0] = window(APP, LEFT, LEFT_HALF, button(LEFT, "Next", 20, 20)).getId());
        assertEquals(r.toString(), "[false]", r.optString("same"));
        assertEquals(id[0], r.getInt("id"));

        ask.put("window", args("package", "com.example.gone")).put("wait_ms", 1200);
        long at = SystemClock.uptimeMillis();
        assertEquals("window_not_found", dispatch("same_window", ask).optString("error_code"));
        long took = SystemClock.uptimeMillis() - at;
        assertTrue("it took " + took, took >= 1150 && took < 3000);
    }

    @Test public void theComparisonBeforeAWaitEndsWithAPauseAndAtAProtectedApp() throws Exception {
        window(APP, RIGHT, RIGHT_HALF, button(RIGHT, "Other", 170, 20));
        divider(158);
        JSONObject ask = args("window", args("package", LEFT), "others", new JSONArray().put(args("package", RIGHT)),
                "wait_ms", 8000);
        long at = SystemClock.uptimeMillis();
        JSONObject r = dispatch("same_window", ask, 1000, () -> InputPauseGuard.setPaused(TestApp.app(), true));
        assertEquals(r.toString(), "paused", r.optString("error_code"));
        assertTrue("it went on after the pause", SystemClock.uptimeMillis() - at < 4000);
        InputPauseGuard.setPaused(TestApp.app(), false);

        String bank = "com.example.bank";
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, bank).commit();
        at = SystemClock.uptimeMillis();
        r = dispatch("same_window", ask, 1000, () -> window(APP, bank, LEFT_HALF, button(bank, "Pay", 20, 20)));
        assertEquals(r.toString(), "blocked_app", r.optString("error_code"));
        assertTrue("it went on at a protected app", SystemClock.uptimeMillis() - at < 4000);
    }

    /** What the comparison took is part of the time the wait has. */
    @Test public void theTimeOfTheComparisonCountsForTheWait() throws Exception {
        window(APP, RIGHT, RIGHT_HALF, button(RIGHT, "Other", 170, 20));
        divider(158);
        long at = SystemClock.uptimeMillis();
        JSONObject r = dispatch("wait", args("text", "Next", "window", "right", "timeout_ms", 3000, "waited_ms", 2500,
                "return_tree", false));
        long took = SystemClock.uptimeMillis() - at;
        assertFalse(r.toString(), r.optBoolean("matched"));
        assertTrue(r.toString(), r.getLong("waited_ms") >= 3000);
        assertTrue("it took " + took, took < 2000);
    }

    // ------------------------------------------------ the same after an input, and for the call that follows it

    private static final int[] NEVER = {60, 60_000};

    /** What the left half, or the screen without an app beside, holds first, and what the input makes of it. */
    private AccessibilityWindowInfo page(String text, boolean beside, Runnable onPress) {
        Rect place = beside ? LEFT_HALF : new Rect(0, 0, 320, 470);
        Node b = button(LEFT, text, 20, 20);
        AccessibilityWindowInfo w = window(APP, LEFT, place, b);
        shadowOf(b.info).setOnPerformActionListener((action, x) -> {
            onPress.run();
            return true;
        });
        if (beside) {
            window(APP, RIGHT, RIGHT_HALF, button(RIGHT, "Other", 170, 20));
            divider(158);
        }
        return w;
    }

    /**
     * One call around a change of screens: from[0] ms after the input, or at once for a read, the page is off the list
     * ("gone"), still on it without content ("emptied"), or the next one is there without content ("next"). from[1] ms
     * later that one is complete.
     */
    private JSONObject around(String kind, boolean beside, int[] from, String action, JSONObject p) throws Exception {
        a.clear();
        long[] pressed = {0};
        AccessibilityWindowInfo[] w = {page("First", beside, () -> pressed[0] = SystemClock.uptimeMillis()), null};
        int[] step = {0};
        Runnable phone = () -> {
            long t = SystemClock.uptimeMillis() - pressed[0];
            if (pressed[0] == 0) return;
            if (step[0] == 0 && t >= from[0]) {
                step[0] = 1;
                if (kind.equals("emptied")) {
                    shadowOf(w[0]).setRoot(null);
                    return;
                }
                a.clear();
                if (kind.equals("next")) a.window(APP, LEFT, beside ? LEFT_HALF : new Rect(0, 0, 320, 470), null);
                if (beside) window(APP, RIGHT, RIGHT_HALF, button(RIGHT, "Other", 170, 20));
                if (beside) divider(158);
            } else if (step[0] == 1 && t >= from[0] + from[1]) {
                step[0] = 2;
                a.clear();
                page("Second", beside, () -> { });
            }
        };
        if (!action.equals("click")) {
            pressed[0] = SystemClock.uptimeMillis();
            phone.run();
        }
        onTick = phone;
        long at = SystemClock.uptimeMillis();
        JSONObject r = dispatch(action, p);
        took = SystemClock.uptimeMillis() - at;
        onTick = null;
        return r;
    }

    private long took;

    @Test public void theAnswerToAnInputWaitsForTheNextPage() throws Exception {
        for (String kind : new String[] {"gone", "emptied", "next"}) {
            for (boolean beside : new boolean[] {true, false}) {
                for (Object name : beside ? new Object[] {"left", LEFT, "id"} : new Object[] {LEFT}) {
                    boolean byId = name.equals("id");
                    // The id is known only once the page is there: it is the next one the fake gives.
                    Object window = byId ? args("id", nextId()) : name;
                    JSONObject r = around(kind, beside, new int[] {60, 900}, "click", args("text", "First", "window", window));
                    String what = kind + (beside ? " beside" : " alone") + " by " + name + " after " + took + " ms: " + r;
                    assertEquals(what, "sent", r.optString("outcome"));
                    assertTrue(what, r.has("screen") && r.getJSONObject("screen").getString("tree").contains("Second"));
                    assertEquals(what, "false", r.optString("app_changed"));
                    assertEquals(what, byId, r.has("window_gone"));
                    assertFalse(what, r.has("windows") || r.has("hint"));
                }
            }
            JSONObject r = around(kind, true, new int[] {60, 400}, "click", args("text", "First", "window", "left", "settle", "fast"));
            assertTrue(kind + " fast after " + took + " ms: " + r, r.has("screen")
                    && r.getJSONObject("screen").getString("tree").contains("Second"));
        }
    }

    private int nextId() {
        int id = window(APP, LEFT, LEFT_HALF).getId() + 1;
        a.clear();
        return id;
    }

    @Test public void aCallThatNamesTheHalfWaitsForTheNextPage() throws Exception {
        for (String kind : new String[] {"gone", "emptied", "next"}) {
            for (Object name : new Object[] {"left", LEFT}) {
                JSONObject r = around(kind, true, new int[] {0, 400}, "get_tree", args("window", name));
                assertTrue(kind + " by " + name + ": " + r, r.has("screen")
                        && r.getJSONObject("screen").getString("tree").contains("Second"));
                assertTrue(kind + " by " + name + ": " + took, took < 1200);
            }
            JSONObject r = around(kind, true, new int[] {0, 400}, "find", args("text", "Second", "window", "left"));
            assertEquals(kind + ": " + r, 1, r.optInt("count"));
            // So does an input: what it names has not come yet.
            r = around(kind, false, new int[] {0, 400}, "scroll", args("window", LEFT, "direction", "down", "return_tree", false));
            assertNotEquals(kind + ": " + r, "window_not_found", r.optString("error_code"));
        }
    }

    /** A service whose app changes its screen in the middle of a call: when that looks at the windows for the n-th time. */
    public static class Restless extends PhoneAccessibilityService {
        volatile int looks;
        volatile Runnable then;

        @Override public java.util.List<AccessibilityWindowInfo> getWindows() {
            if (looks > 0 && --looks == 0) then.run();
            return super.getWindows();
        }
    }

    /** What an app shows after each tap: a field with the focus and a button. */
    private Node[] editor(String text) {
        Node field = Node.of(LEFT, "android.widget.EditText", 10, 100, 150, 140).edit().focus();
        shadowOf(field.info).setOnPerformActionListener((action, x) -> {
            if (action == AccessibilityNodeInfo.ACTION_SET_TEXT) {
                field.text(x.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE).toString());
            }
            return true;
        });
        return new Node[] {button(LEFT, text, 20, 20), field};
    }

    @Test public void aWindowThatChangesInTheMiddleOfAnInputIsWaitedFor() throws Exception {
        a = new A11y(Restless.class);
        Restless svc = (Restless) a.service;
        PhoneAccessibilityService.instance = svc;
        rpc = new RpcDispatcher(svc);
        for (Object name : new Object[] {"left", LEFT, "id"}) {
            for (String action : new String[] {"type", "click", "key", "find", "get_tree"}) {
                boolean reached = true;
                for (int n = 1; n < 8 && reached; n++) {
                    a.clear();
                    AccessibilityWindowInfo first = window(APP, LEFT, LEFT_HALF, editor("Next"));
                    window(APP, RIGHT, RIGHT_HALF, button(RIGHT, "Other", 170, 20));
                    divider(158);
                    long[] left = {0};
                    svc.then = () -> {
                        left[0] = SystemClock.uptimeMillis();
                        if (name.equals("id")) shadowOf(first).setRoot(null);
                        else a.clear().window(APP, LEFT, LEFT_HALF, null);
                    };
                    onTick = () -> {
                        if (left[0] == 0 || SystemClock.uptimeMillis() - left[0] < 200) return;
                        left[0] = 0;
                        Node root = Node.of(LEFT, "FrameLayout", 0, 0, 158, 470).add(editor("Next"));
                        if (name.equals("id")) {
                            root.into(first);
                            shadowOf(first).setRoot(root.info);
                        } else {
                            a.clear().window(APP, LEFT, LEFT_HALF, root);
                        }
                    };
                    JSONObject p = args("window", name.equals("id") ? args("id", first.getId()) : name);
                    if (!action.equals("find") && !action.equals("get_tree")) p.put("return_tree", false).put("settle", "none");
                    if (!action.equals("get_tree")) p.put(action.equals("key") ? "key" : "text", action.equals("key") ? "backspace" : "Next");
                    svc.looks = n;
                    JSONObject r = dispatch(action, p);
                    reached = svc.looks == 0;
                    svc.looks = 0;
                    onTick = null;
                    String what = action + " by " + name + ", changed at look " + n + ": " + r;
                    assertNotEquals(what, "window_not_found", r.optString("error_code"));
                    if (action.equals("type")) assertEquals(what, "sent", r.optString("outcome"));
                    if (action.equals("find")) assertEquals(what, 1, r.optInt("count"));
                    if (action.equals("get_tree")) assertTrue(what, r.getJSONObject("screen").getString("tree").contains("Next"));
                }
            }
        }
    }

    /**
     * The next page can be there at once. The call then goes to it, whether it had found its window already or not: the
     * client named no node and did nothing wrong. A node_id that is not in the named window is refused as ever.
     */
    @Test public void anInputGoesToTheWindowThatTookThePlaceInTheMiddleOfIt() throws Exception {
        a = new A11y(Restless.class);
        Restless svc = (Restless) a.service;
        PhoneAccessibilityService.instance = svc;
        rpc = new RpcDispatcher(svc);
        for (Object name : new Object[] {"left", LEFT}) {
            for (String[] c : new String[][] {{"click", "{'text':'Next'}"}, {"click", "{'text':'Next','settle':'fast'}"},
                    {"type", "{'text':'Hi','target':{'class':'EditText'}}"}, {"drag", "{'from':'Next','to':{'class':'EditText'},'hold_ms':0}"}}) {
                int moved = 0;
                for (int n = 1; n <= 12; n++) {
                    a.clear();
                    window(APP, LEFT, LEFT_HALF, editor("Next"));
                    window(APP, RIGHT, RIGHT_HALF, button(RIGHT, "Other", 170, 20));
                    divider(158);
                    Node[] next = editor("Next");
                    svc.then = () -> {
                        a.clear();
                        window(APP, LEFT, LEFT_HALF, next);
                        window(APP, RIGHT, RIGHT_HALF, button(RIGHT, "Other", 170, 20));
                        divider(158);
                    };
                    JSONObject p = new JSONObject(c[1].replace('\'', '"')).put("window", name).put("return_tree", false);
                    if (!p.has("settle")) p.put("settle", "none");
                    svc.looks = n;
                    JSONObject r = dispatch(c[0], p, Long.MAX_VALUE, null);
                    svc.looks = 0;
                    String what = c[0] + " " + p + ", replaced at look " + n + ": " + r;
                    assertEquals(what, "sent", r.optString("outcome"));
                    if (!shadowOf(next[0].info).getPerformedActions().isEmpty() || !shadowOf(next[1].info).getPerformedActions().isEmpty()) moved++;
                }
                if (!"drag".equals(c[0])) assertTrue(c[0] + c[1] + " by " + name + ": " + moved, moved > 5);
            }
        }
        JSONObject seen = dispatch("find", args("text", "Other", "window", "right"));
        JSONObject r = dispatch("click", args("window", "left", "node_id", seen.getJSONArray("matches").getJSONObject(0).getInt("node_id")));
        assertEquals(r.toString(), "invalid_args", r.optString("error_code"));
        assertTrue(r.toString(), r.optString("error").contains("node_id is not in the requested window"));
    }

    // ------------------------------------------------ what the last input adds or enables

    /** Android hears of a page's change a moment after it: a button that a tap enabled still looks disabled to the next call. */
    @Test public void aControlThatAnInputEnablesGetsTheMomentItTakes() throws Exception {
        for (String how : new String[] {"text", "node_id", "type"}) laterThanItsTap(how, "node_disabled");
    }

    @Test public void aControlThatAnInputBringsGetsTheMomentItTakes() throws Exception {
        for (String how : new String[] {"text", "type"}) laterThanItsTap(how, "no_match");
    }

    private void laterThanItsTap(String how, String refusal) throws Exception {
        a.clear();
        Node time = button(LEFT, "10:30", 20, 20), go = button(LEFT, "Continue", 20, 80);
        Node field = editor("")[1].hint("Name");
        for (Node n : new Node[] {go, field}) {
            if (refusal.equals("no_match")) n.info.setVisibleToUser(false);
            else n.disable();
        }
        long[] pressed = {0};
        shadowOf(time.info).setOnPerformActionListener((action, x) -> {
            pressed[0] = SystemClock.uptimeMillis();
            return true;
        });
        window(APP, LEFT, LEFT_HALF, time, go, field);
        window(APP, RIGHT, RIGHT_HALF, button(RIGHT, "Other", 170, 20));
        JSONObject tree = dispatch("get_tree", args("window", "left", "format", "json")).getJSONObject("screen");
        JSONObject next = how.equals("type") ? args("text", "Ann", "target", args("hint", "Name")) : args("text", "Continue");
        AccessibilityNodeInfo[] held = {null};
        if (how.equals("node_id")) {
            // The fake node of a tree does not hear of a change by itself.
            held[0] = held("Continue");
            JSONArray nodes = tree.getJSONArray("nodes");
            for (int i = 0; i < nodes.length(); i++) {
                if ("Continue".equals(nodes.getJSONObject(i).optString("text"))) next = args("node_id", nodes.getJSONObject(i).getInt("node_id"));
            }
        }
        next.put("window", "left").put("return_tree", false).put("settle", "none").put("_caller_id", "one");
        String action = how.equals("type") ? "type" : "click";
        JSONObject tap = args("text", "10:30", "window", "left", "return_tree", false, "settle", "none", "_caller_id", "one");
        // Nothing was sent just before, or only by someone else in another window: the answer comes at once.
        for (int other = 0; other < 2; other++) {
            Thread.sleep(other == 0 ? 2100 : 0);
            if (other == 1) dispatch("click", args("text", "Other", "window", "right", "return_tree", false, "settle", "none", "_caller_id", "two"));
            long at = SystemClock.uptimeMillis();
            JSONObject r = dispatch(action, new JSONObject(next.toString()));
            assertEquals(how + r, refusal, r.optString("error_code"));
            assertTrue(how + " took " + (SystemClock.uptimeMillis() - at), SystemClock.uptimeMillis() - at < 400);
        }
        assertEquals("sent", dispatch("click", new JSONObject(tap.toString())).optString("outcome"));
        JSONObject r = dispatch(action, new JSONObject(next.toString()));
        assertEquals("it stays so: " + how + r, refusal, r.optString("error_code"));
        long took = SystemClock.uptimeMillis() - pressed[0];
        assertTrue(how + " took " + took, took >= 700 && took < 2000);

        onTick = () -> {
            if (SystemClock.uptimeMillis() - pressed[0] < 300) return;
            for (Node n : new Node[] {go, field}) {
                n.info.setEnabled(true);
                n.info.setVisibleToUser(true);
            }
            if (held[0] != null) held[0].setEnabled(true);
        };
        pressed[0] = Long.MAX_VALUE / 2;
        assertEquals("sent", dispatch("click", tap).optString("outcome"));
        r = dispatch(action, next);
        onTick = null;
        assertEquals(how + ": " + r, "sent", r.optString("outcome"));
    }

    private AccessibilityNodeInfo held(String text) {
        for (Object tree : ReflectionHelpers.<Map<?, ?>>getField(a.service, "scopedCurrent").values()) {
            for (Object e : ReflectionHelpers.<List<?>>getField(tree, "entries")) {
                AccessibilityNodeInfo n = ReflectionHelpers.getField(e, "node");
                if (text.contentEquals(n.getText() == null ? "" : n.getText())) return n;
            }
        }
        throw new AssertionError(text);
    }

    /** No other window ever gets the id of one that is gone, and tsfunnel looks for a picture's window itself. */
    @Test public void whatCannotComeIsNotWaitedFor() throws Exception {
        for (Object[] c : new Object[][] {{"get_tree", args("window", args("id", 999))}, {"click", args("text", "First", "window", 999)},
                {"screenshot", args("window", "left", "_no_wait", true)}}) {
            JSONObject r = around("gone", true, NEVER.clone(), "get_tree", args("window", "right"));
            assertTrue(r.toString(), r.has("screen"));
            a.clear();
            window(APP, RIGHT, RIGHT_HALF, button(RIGHT, "Other", 170, 20));
            divider(158);
            long at = SystemClock.uptimeMillis();
            r = dispatch((String) c[0], (JSONObject) c[1]);
            long ms = SystemClock.uptimeMillis() - at;
            assertEquals(r.toString(), "window_not_found", r.optString("error_code"));
            assertTrue(c[0] + " took " + ms, ms < 400);
        }
        // A listed window is enough for a picture, whatever is in it.
        a.clear();
        a.window(APP, LEFT, LEFT_HALF, null);
        divider(158);
        long at = SystemClock.uptimeMillis();
        dispatch("screenshot", args("window", "left"));
        assertTrue("" + (SystemClock.uptimeMillis() - at), SystemClock.uptimeMillis() - at < 400);
    }

    @Test public void anAppBehindAProtectedOneIsNotWaitedFor() throws Exception {
        String bank = "com.example.bank";
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, bank).commit();
        a.app("Bank", Node.of(bank, "FrameLayout", 0, 0, 320, 470).add(button(bank, "Pay", 20, 20)));
        long at = SystemClock.uptimeMillis();
        JSONObject r = dispatch("get_tree", args("window", "left"));
        assertEquals(r.toString(), "blocked_app", r.optString("error_code"));
        assertTrue("" + (SystemClock.uptimeMillis() - at), SystemClock.uptimeMillis() - at < 400);
    }

    @Test public void aPlaceThatStaysEmptySaysOnlyWhatWasSeen() throws Exception {
        JSONObject r = around("gone", true, NEVER, "click", args("text", "First", "window", "left"));
        assertEquals(r.toString(), "sent", r.optString("outcome"));
        assertTrue(r.toString(), r.getBoolean("window_gone") && r.getBoolean("window_changed") && r.has("windows"));
        assertFalse("no app was seen there: " + r, r.has("app_changed") || r.has("screen"));
        assertTrue("settling has waited for it already: " + took, took < 2600);

        r = around("emptied", true, NEVER, "click", args("text", "First", "window", "left"));
        assertTrue(r.toString(), r.has("windows") && r.optString("hint").contains("read it again"));
        assertFalse(r.toString(), r.has("window_gone") || r.has("screen"));

        r = around("gone", true, NEVER, "click", args("text", "First", "window", "left", "settle", "none"));
        assertTrue("no settling, no waiting: " + took, took < 400);
    }

    // ------------------------------------------------ a page that is in front before it shows anything

    /**
     * One click whose next page starts slowly: 60 ms later it is in front without anything in it ("bare"), or complete
     * but missing in the list of windows, where the last one still is ("unlisted"), or a browser whose page shows nothing
     * ("web"). ready ms after that all is there.
     */
    private JSONObject starting(String kind, int ready, JSONObject p) throws Exception {
        a.clear();
        long[] pressed = {0};
        AccessibilityWindowInfo first = page("First", false, () -> pressed[0] = SystemClock.uptimeMillis());
        front(first);
        int[] step = {0};
        onTick = () -> {
            long t = SystemClock.uptimeMillis() - pressed[0];
            if (pressed[0] == 0) return;
            if (step[0] == 0 && t >= 60) {
                step[0] = 1;
                Rect full = new Rect(0, 0, 320, 470);
                a.clear();
                AccessibilityWindowInfo next = kind.equals("bare") ? window(APP, LEFT, full) : kind.equals("web") ? browser(410) : page("Second", false, () -> { });
                front(next);
                if (kind.equals("unlisted")) shadowOf(a.service).setWindows(java.util.Collections.singletonList(first));
            } else if (step[0] == 1 && t >= 60 + ready) {
                step[0] = 2;
                a.clear();
                front(kind.equals("web") ? browser(410, web(Node.of(LEFT, "TextView", 0, 60, 320, 100)).text("Second")) : page("Second", false, () -> { }));
            }
        };
        long at = SystemClock.uptimeMillis();
        JSONObject r = dispatch("click", p);
        took = SystemClock.uptimeMillis() - at;
        onTick = null;
        return r;
    }

    private void front(AccessibilityWindowInfo w) {
        shadowOf(w).setActive(true);
        shadowOf(w).setFocused(true);
        shadowOf(a.service).setRootInActiveWindow(w.getRoot());
    }

    @Test public void theAnswerToAnInputWaitsForAPageThatShowsNothingYet() throws Exception {
        for (String kind : new String[] {"bare", "unlisted"}) {
            for (Object window : new Object[] {null, LEFT}) {
                if (window != null && kind.equals("unlisted")) continue; // a window by name is one of the list
                for (String settle : new String[] {"normal", "fast"}) {
                    JSONObject p = args("text", "First", "settle", settle);
                    if (window != null) p.put("window", window);
                    JSONObject r = starting(kind, settle.equals("fast") ? 700 : 1500, p);
                    String what = kind + ", window " + window + ", " + settle + ", after " + took + " ms: " + r;
                    assertEquals(what, "sent", r.optString("outcome"));
                    assertTrue(what, r.has("screen") && r.getJSONObject("screen").getString("tree").contains("Second"));
                    assertEquals(what, a.service.getWindows().get(0).getId(),
                            r.getJSONObject("screen").getJSONArray("windows").getJSONObject(0).getInt("id"));
                    assertFalse(what, r.has("window_gone") || r.has("hint"));
                }
            }
        }
        JSONObject r = starting("bare", 1500, args("text", "First", "settle", "none"));
        assertTrue("no settling, no waiting: " + took, took < 400);
        assertEquals(r.toString(), "sent", r.optString("outcome"));
    }

    private static Node web(Node n) {
        n.info.getExtras().putCharSequence("AccessibilityNodeInfo.chromeRole", "x");
        return n;
    }

    /** A bar with a button, and a web page of this height. */
    private AccessibilityWindowInfo browser(int height, Node... content) {
        Node view = Node.of(LEFT, "android.webkit.WebView", 0, 60, 320, 60 + height);
        view.add(web(Node.of(LEFT, "android.webkit.WebView", 0, 60, 320, 60 + height)).add(content));
        return window(APP, LEFT, new Rect(0, 0, 320, 470), button(LEFT, "Load", 20, 20), view);
    }

    /** The bars of a browser are there long before the page: they are not what the input led to. */
    @Test public void theAnswerToAnInputWaitsForAWebPageThatShowsNothingYet() throws Exception {
        for (String settle : new String[] {"normal", "fast"}) {
            JSONObject r = starting("web", settle.equals("fast") ? 700 : 1500, args("text", "First", "settle", settle));
            String what = settle + ", after " + took + " ms: " + r;
            assertTrue(what, r.getJSONObject("screen").getString("tree").contains("Second"));
            assertFalse(what, r.has("hint"));
        }
        // One that stays empty is waited for once, and the answer says so.
        JSONObject r = starting("web", 60_000, args("text", "First"));
        assertTrue(took + ": " + r, took >= 2500 && took < 4500 && r.getString("hint").contains("web page has nothing"));
        assertTrue(r.toString(), r.getJSONObject("screen").getString("tree").contains("Load"));
        r = starting("web", 60_000, args("text", "First"));
        assertTrue("and then no more: " + took + ": " + r, took < 1500 && r.getString("hint").contains("web page has nothing"));
        // Any look at the page that finds something on it ends that.
        a.clear();
        front(browser(410, web(Node.of(LEFT, "TextView", 0, 60, 320, 100)).text("Third")));
        dispatch("get_tree", args());
        r = starting("web", 1500, args("text", "First"));
        assertTrue(took + ": " + r, r.getJSONObject("screen").getString("tree").contains("Second"));
        // An empty view for an advertisement is not the page.
        starting("web", 0, args("text", "First"));
        a.clear();
        front(page("First", false, () -> {
            a.clear();
            front(browser(100));
        }));
        long at = SystemClock.uptimeMillis();
        r = dispatch("click", args("text", "First"));
        took = SystemClock.uptimeMillis() - at;
        assertTrue(took + ": " + r, took < 1500 && !r.optString("hint").contains("web page"));
    }

    /** While a heavy page loads, Samsung Internet has no node for it for seconds: only its bars are in the tree. */
    @Test public void aLinkIsAnsweredWithItsPage() throws Exception {
        for (String kind : new String[] {"browser", "late", "never", "app"}) {
            String app = kind.equals("app") ? RIGHT : LEFT;
            if (kind.equals("browser")) {
                ComponentName main = new ComponentName(LEFT, LEFT + ".Main");
                shadowOf(TestApp.app().getPackageManager()).addActivityIfNotPresent(main);
                IntentFilter browser = new IntentFilter(Intent.ACTION_MAIN);
                browser.addCategory(Intent.CATEGORY_APP_BROWSER);
                shadowOf(TestApp.app().getPackageManager()).addIntentFilterForActivity(main, browser);
            }
            a.clear();
            front(window(APP, app, new Rect(0, 0, 320, 470), button(app, "Tabs", 20, 20), button(app, "Reload", 100, 20)));
            long at = SystemClock.uptimeMillis();
            onTick = kind.equals("never") || kind.equals("app") ? null : () -> {
                if (SystemClock.uptimeMillis() < at + (kind.equals("late") ? 3500 : 900)) return;
                onTick = null;
                a.clear();
                front(browser(410, web(Node.of(LEFT, "TextView", 0, 60, 320, 100)).text("Article")));
            };
            JSONObject out = new JSONObject().put("outcome", "sent");
            Ask.begin(SystemClock.uptimeMillis() + 20_000);
            a.service.finishAction(out, null, at, args("url", "https://example.com/"));
            took = SystemClock.uptimeMillis() - at;
            String what = kind + " after " + took + ": " + out, tree = out.getJSONObject("screen").getString("tree");
            boolean comes = kind.equals("browser") || kind.equals("late");
            assertEquals(what, comes, tree.contains("Article"));
            assertEquals(what, kind.equals("never"), out.optString("hint").contains("phone_wait"));
            assertTrue(what, kind.equals("never") ? took >= 4500 && took < 8000 : kind.equals("app") ? took < 1500 : took < 5500);
        }
    }

    /** A dialog over another can make a browser hide all of a page. Whoever reads or searches it then is told. */
    @Test public void aWebPageWithNothingToReadIsNotTakenForItsEnd() throws Exception {
        for (String kind : new String[] {"empty", "full", "advertisement"}) {
            a.clear();
            Node[] words = "full".equals(kind) ? new Node[] {web(Node.of(LEFT, "TextView", 0, 60, 320, 100)).text("Third")} : new Node[0];
            front(browser("advertisement".equals(kind) ? 100 : 410, words));
            boolean told = "empty".equals(kind);
            JSONObject tree = dispatch("get_tree", args());
            assertEquals(tree.toString(), told, tree.optString("hint").contains("web page has nothing"));
            JSONObject click = dispatch("click", args("text", "1 hour before"));
            assertEquals(click.toString(), "no_match", click.getString("error_code"));
            assertEquals(click.toString(), told, click.optString("hint").contains("web page has nothing"));
            JSONObject scroll = dispatch("scroll", args("until_text", "1 hour before"), 60_000, () -> { });
            assertEquals(scroll.toString(), !told, scroll.optBoolean("reached_end"));
            assertEquals(scroll.toString(), told, scroll.optString("hint").contains("web page has nothing"));
            assertFalse(scroll.toString(), scroll.has("max_scrolls_reached") || scroll.optBoolean("found"));
        }
    }

    /** Keys look for the focus, and only in nodes as Android gives them. */
    private static void seal(Node n, boolean sealed) {
        ReflectionHelpers.callInstanceMethod(n.info, "setSealed", ReflectionHelpers.ClassParameter.from(boolean.class, sealed));
        for (Node k : n.kids()) seal(k, sealed);
    }

    private static void show(Node n, boolean visible) {
        seal(n, false);
        n.info.setVisibleToUser(visible);
        seal(n, true);
    }

    /** One that had something to read is most likely hidden by a dialog, and the key that helps may have to be sent twice. */
    @Test @Config(sdk = 34) public void aWebPageThatBecomesEmptyIsProbablyHiddenByADialog() throws Exception {
        Node load = button(LEFT, "Load", 20, 20), repeat = web(Node.of(LEFT, "Button", 0, 60, 320, 100)).text("Repeat").click();
        shadowOf(load.info).setOnPerformActionListener((action, x) -> {
            show(repeat, false);
            return true;
        });
        Node view = Node.of(LEFT, "android.webkit.WebView", 0, 60, 320, 470);
        view.add(web(Node.of(LEFT, "android.webkit.WebView", 0, 60, 320, 470)).add(repeat));
        Node root = Node.of(LEFT, "FrameLayout", 0, 0, 320, 470).add(load, view);
        a.app(LEFT, root);
        seal(root, true);
        String hidden = "a dialog on it probably hides";
        assertFalse(dispatch("get_tree", args()).has("hint"));
        JSONObject r = dispatch("click", args("text", "Load"));
        assertTrue(r.toString(), r.optString("hint").contains(hidden));
        // The key brings it back in Chrome alone: in Samsung Internet it goes to the address field.
        assertTrue(r.toString(), r.optString("hint").contains("click by x/y") && r.optString("hint").contains("In Chrome, phone_key dpad_down, without window,"));
        r = dispatch("get_tree", args());
        assertTrue(r.toString(), r.optString("hint").contains(hidden));
        r = dispatch("click", args("text", "Every week"));
        assertTrue(r.toString(), r.optString("hint").contains(hidden));
        for (int i = 0; i < 2; i++) {
            r = dispatch("key", args("key", "dpad_down"));
            assertEquals(r.toString(), "sent", r.optString("outcome"));
            assertTrue(r.toString(), r.optString("hint").contains(hidden));
        }
        show(repeat, true);
        r = dispatch("key", args("key", "dpad_down"));
        assertTrue(r.toString(), !r.has("hint") && r.getJSONObject("screen").getString("tree").contains("Repeat"));

        // A page that is a canvas never had anything, and is not told of at each key.
        a.clear();
        Node canvas = Node.of(LEFT, "FrameLayout", 0, 0, 320, 470).add(Node.of(LEFT, "android.webkit.WebView", 0, 60, 320, 470)
                .add(web(Node.of(LEFT, "android.webkit.WebView", 0, 60, 320, 470))));
        a.app(LEFT, canvas);
        seal(canvas, true);
        r = dispatch("get_tree", args());
        assertTrue(r.toString(), r.optString("hint").contains("web page has nothing"));
        assertTrue(r.toString(), r.optString("hint").contains("click by x/y") && !r.optString("hint").contains("dpad_down"));
        r = dispatch("key", args("key", "dpad_down"));
        assertFalse(r.toString(), r.has("hint"));
    }

    /** Firefox and older engines do not mark what they made: a page of theirs with something on it is not an empty one. */
    @Test public void aPageOfABrowserThatMarksNothingIsNotEmpty() throws Exception {
        for (boolean filled : new boolean[] {true, false}) {
            a.clear();
            front(page("First", false, () -> {
                a.clear();
                Node page = Node.of(LEFT, "android.webkit.WebView", 0, 60, 320, 470);
                if (filled) page.add(Node.of(LEFT, "TextView", 0, 60, 320, 100).text("Second"));
                front(window(APP, LEFT, new Rect(0, 0, 320, 470), button(LEFT, "Load", 20, 20),
                        Node.of(LEFT, "org.mozilla.geckoview.GeckoView", 0, 60, 320, 470).add(page)));
            }));
            long at = SystemClock.uptimeMillis();
            JSONObject r = dispatch("click", args("text", "First"));
            took = SystemClock.uptimeMillis() - at;
            String what = filled + " after " + took + " ms: " + r;
            assertEquals(what, filled, r.getJSONObject("screen").getString("tree").contains("Second"));
            assertEquals(what, !filled, r.optString("hint").contains("web page has nothing"));
            assertEquals(what, !filled, took >= 2500);
        }
    }

    /** A game shows nothing to read, ever. That is waited for once, until it shows something after all. */
    @Test public void anAppThatShowsNothingIsWaitedForOnce() throws Exception {
        JSONObject p = args("text", "First");
        JSONObject r = starting("bare", 60_000, p);
        assertEquals(r.toString(), 0, r.getJSONObject("screen").getInt("node_count"));
        assertTrue("the first time: " + took, took >= 2500 && took < 4500);
        for (int i = 0; i < 2; i++) {
            starting("bare", 60_000, p);
            assertTrue("and then no more: " + took, took < 1500);
        }
        // It does show something: the next empty page is one that is starting again.
        r = starting("bare", 0, p);
        assertTrue(r.toString(), r.getJSONObject("screen").getInt("node_count") > 0);
        r = starting("bare", 1500, p);
        assertTrue(took + ": " + r, r.getJSONObject("screen").getString("tree").contains("Second"));
    }

    /** The answer has to leave the phone in time, also near the end of a script. Such a short wait proves nothing. */
    @Test public void theWaitForAPageLeavesTimeForTheAnswer() throws Exception {
        for (int i = 0; i < 2; i++) {
            a.clear();
            front(page("First", false, () -> {
                a.clear();
                front(window(APP, LEFT, new Rect(0, 0, 320, 470)));
            }));
            long at = SystemClock.uptimeMillis();
            JSONObject r = rpc.dispatch("click", args("text", "First"), at + 3000, "test", 0);
            took = SystemClock.uptimeMillis() - at;
            assertEquals(r.toString(), "sent", r.optString("outcome"));
            assertTrue("time " + i + " took " + took, took >= 1400 && took < 2300);
        }
    }

    /** What is there is only nothing to read: no wait at all. */
    @Test public void aPictureWithoutTextIsNotWaitedFor() throws Exception {
        for (int i = 0; i < 2; i++) {
            a.clear();
            AccessibilityWindowInfo w = page("First", false, () -> {
                a.clear();
                front(window(APP, LEFT, new Rect(0, 0, 320, 470), Node.of(LEFT, "SurfaceView", 0, 0, 100, 100)));
            });
            front(w);
            long at = SystemClock.uptimeMillis();
            JSONObject r = dispatch("click", args("text", "First"));
            took = SystemClock.uptimeMillis() - at;
            assertEquals(r.toString(), 0, r.getJSONObject("screen").getInt("node_count"));
            assertTrue("it took " + took, took < 1500);
        }
    }

    /** The list of recent apps is there at once, and its cards come in from outside the screen. */
    @Test public void whatMovesInIsWaitedForBriefly() throws Exception {
        a.clear();
        long[] opened = {0};
        front(page("First", false, () -> {
            opened[0] = SystemClock.uptimeMillis();
            a.clear();
            front(window(APP, HOME, new Rect(0, 0, 320, 470), Node.of(HOME, "FrameLayout", 0, 0, 320, 470).add(Node.of(HOME, "FrameLayout", 0, 0, 320, 400))));
        }));
        onTick = () -> {
            if (opened[0] == 0 || SystemClock.uptimeMillis() < opened[0] + 300) return;
            onTick = null;
            a.clear();
            front(window(APP, HOME, new Rect(0, 0, 320, 470), Node.of(HOME, "FrameLayout", 0, 0, 320, 470).add(button(HOME, "Chat", 20, 20))));
        };
        JSONObject r = dispatch("click", args("text", "First"));
        assertTrue(r.toString(), r.getJSONObject("screen").getString("tree").contains("Chat"));
    }

    @Test public void theWaitForAPageEndsWithAPauseAndAtAProtectedApp() throws Exception {
        long[] at = {0};
        a.clear();
        String bank = "com.example.bank";
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, bank).commit();
        for (boolean pause : new boolean[] {false, true}) {
            a.clear();
            front(page("First", false, () -> {
                a.clear();
                front(window(APP, LEFT, new Rect(0, 0, 320, 470)));
            }));
            at[0] = SystemClock.uptimeMillis();
            JSONObject r = dispatch("click", args("text", "First"), 1200, () -> {
                if (pause) {
                    InputPauseGuard.setPaused(TestApp.app(), true);
                } else {
                    a.clear();
                    front(window(APP, bank, new Rect(0, 0, 320, 470), button(bank, "Pay", 20, 20)));
                }
            });
            took = SystemClock.uptimeMillis() - at[0];
            InputPauseGuard.setPaused(TestApp.app(), false);
            assertTrue("pause " + pause + ": " + took + " " + r, took < 2400);
            assertFalse(r.toString(), r.toString().contains("Pay"));
            if (!pause) assertEquals(r.toString(), "blocked_app", r.getJSONObject("screen").optString("error"));
        }
    }

    /** An answer that comes later must not say that the screen is on when it is not any more. */
    @Test public void theWaitForAPageSaysWhenTheScreenWentDark() throws Exception {
        android.os.PowerManager power = TestApp.app().getSystemService(android.os.PowerManager.class);
        for (Object window : new Object[] {null, LEFT}) {
            a.clear();
            front(page("First", false, () -> {
                a.clear();
                front(window(APP, LEFT, new Rect(0, 0, 320, 470)));
            }));
            JSONObject p = args("text", "First");
            if (window != null) p.put("window", window);
            long at = SystemClock.uptimeMillis();
            JSONObject r = dispatch("click", p, 1000, () -> shadowOf(power).setIsInteractive(false));
            took = SystemClock.uptimeMillis() - at;
            shadowOf(power).setIsInteractive(true);
            assertEquals(r.toString(), "sent", r.optString("outcome"));
            assertTrue("it took " + took, took < 2200);
            assertFalse(r.toString(), r.toString().contains("\"screen_on\":true"));
        }
    }

    // ------------------------------------------------ halves that change places during an input

    /** The answer is about the window the input went to. Whose app stands in its half by then is another client's business. */
    @Test public void theAnswerIsAboutTheWindowOfTheInputWhereverItIs() throws Exception {
        String third = "com.example.third";
        for (String kind : new String[] {"both stay", "the other one is new", "its own is new"}) {
            for (Object name : new Object[] {"left", args("slot", "left", "package", LEFT), LEFT}) {
                for (boolean tree : new boolean[] {true, false}) {
                    a.clear();
                    AccessibilityWindowInfo[] own = {null};
                    own[0] = page("First", true, () -> {
                        AccessibilityWindowInfo other = a.service.getWindows().get(1);
                        a.clear();
                        if (kind.equals("the other one is new")) {
                            window(APP, third, LEFT_HALF, button(third, "Private", 20, 20));
                        } else {
                            shadowOf(other).setBoundsInScreen(LEFT_HALF);
                        }
                        if (kind.equals("its own is new")) window(APP, LEFT, RIGHT_HALF, button(LEFT, "Second", 170, 20));
                        else shadowOf(own[0]).setBoundsInScreen(RIGHT_HALF);
                        java.util.List<AccessibilityWindowInfo> now = new java.util.ArrayList<>(a.service.getWindows());
                        if (!kind.equals("the other one is new")) now.add(other);
                        if (!kind.equals("its own is new")) now.add(own[0]);
                        shadowOf(a.service).setWindows(now);
                    });
                    JSONObject r = dispatch("click", args("text", "First", "window", name, "return_tree", tree,
                            "return_screenshot", !tree));
                    String what = kind + " by " + name + ": " + r;
                    assertEquals(what, "sent", r.optString("outcome"));
                    JSONObject shown = tree ? r.optJSONObject("screen") : r;
                    if (kind.equals("its own is new") && !name.equals(LEFT)) {
                        assertTrue(what, r.optBoolean("window_gone") && !r.has("screen") && !r.has("window"));
                        assertEquals(what, tree, r.has("windows"));
                        continue;
                    }
                    assertFalse(what, r.has("window_gone"));
                    JSONObject w = shown.getJSONObject("window");
                    assertEquals(what, LEFT, w.getString("package"));
                    assertEquals(what, name.equals(LEFT) || !kind.equals("its own is new") ? "right" : "left", w.getString("slot"));
                    if (tree) assertFalse(what, shown.getString("tree").contains("Private") || shown.getString("tree").contains("Other"));
                }
            }
        }
    }

    /** So is the answer to an input that fails: the field refuses the text, and the halves have changed places by then. */
    @Test public void aFailedInputShowsNoOtherWindowEither() throws Exception {
        String third = "com.example.third";
        for (String kind : new String[] {"swap", "next page", "another app", "nothing"}) {
            for (Object name : new Object[] {"left", LEFT}) {
                a.clear();
                AccessibilityWindowInfo[] own = {null};
                Node field = Node.of(LEFT, "EditText", 20, 20, 120, 60).text("Draft");
                field.info.setEditable(true);
                field.info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT);
                own[0] = window(APP, LEFT, LEFT_HALF, field);
                window(APP, RIGHT, RIGHT_HALF, button(RIGHT, "Other", 170, 20));
                divider(158);
                shadowOf(field.info).setOnPerformActionListener((action, x) -> {
                    if (action != android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT) return true;
                    AccessibilityWindowInfo other = a.service.getWindows().get(1), line = a.service.getWindows().get(2);
                    a.clear();
                    java.util.List<AccessibilityWindowInfo> now = new java.util.ArrayList<>();
                    if (kind.equals("swap")) {
                        shadowOf(own[0]).setBoundsInScreen(RIGHT_HALF);
                        shadowOf(other).setBoundsInScreen(LEFT_HALF);
                        now.add(own[0]);
                    } else if (kind.equals("next page")) {
                        now.add(window(APP, LEFT, LEFT_HALF, button(LEFT, "Second", 20, 20)));
                    } else if (kind.equals("another app")) {
                        now.add(window(APP, third, LEFT_HALF, button(third, "Private", 20, 20)));
                    }
                    now.add(other);
                    now.add(line);
                    shadowOf(a.service).setWindows(now);
                    return false;
                });
                JSONObject r = dispatch("type", args("target", args("text", "Draft"), "text", "new", "window", name));
                String what = kind + " by " + name + ": " + r;
                assertTrue(what, r.has("error_code") && !"sent".equals(r.optString("outcome")));
                assertFalse(what, r.toString().contains("Private") || r.toString().contains("\"Other\""));
                if (kind.equals("swap") || kind.equals("next page")) {
                    JSONObject w = r.getJSONObject("screen").getJSONObject("window");
                    assertEquals(what, LEFT, w.getString("package"));
                    assertEquals(what, kind.equals("swap") ? "right" : "left", w.getString("slot"));
                } else {
                    assertTrue(what, r.has("windows") && !r.has("screen"));
                }
            }
        }
    }

    // ------------------------------------------------ a window in front without content

    private void taskbar() {
        window(SYSTEM, HOME, new Rect(0, 440, 320, 470), button(HOME, "Recents", 200, 442));
    }

    @Test public void theAppBehindAClosingDialogIsWaitedFor() throws Exception {
        taskbar();
        AccessibilityWindowInfo app = a.window(APP, "Clock", new Rect(0, 0, 320, 470), null);
        shadowOf(app).setActive(true);
        Node root = Node.of(LEFT, "FrameLayout", 0, 0, 320, 470).add(button(LEFT, "Sunday", 20, 20));
        JSONObject r = dispatch("click", args("text", "Sunday", "return_tree", false), 120, () -> {
            root.into(app);
            shadowOf(app).setRoot(root.info);
            shadowOf(a.service).setRootInActiveWindow(root.info);
        });
        assertEquals(r.toString(), "sent", r.optString("outcome"));
    }

    @Test public void theTaskbarIsNeverTakenForAnAppWithoutContent() throws Exception {
        taskbar();
        a.window(APP, "Clock", new Rect(0, 0, 320, 470), null);
        for (int i = 0; i < 2; i++) {
            long at = SystemClock.uptimeMillis();
            JSONObject screen = dispatch("get_tree", args("settle", "none")).getJSONObject("screen");
            assertEquals(screen.toString(), "no_active_window", screen.optString("error"));
            assertFalse(screen.toString(), screen.has("tree_package"));
            long took = SystemClock.uptimeMillis() - at;
            assertTrue("a state that lasts is waited for once, not each time: " + took, i == 0 || took < 250);
        }
        // Without any app the bars are all there is.
        a.clear();
        taskbar();
        assertTrue(dispatch("get_tree", args()).getJSONObject("screen").getString("tree").contains("Recents"));
    }

    /** What the answer says about the windows is of the same moment as the tree, however long that took to come. */
    @Test public void theWindowsAreThoseOfTheTreeThatWasWaitedFor() throws Exception {
        String bank = "com.x8bit.bitwarden";
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, bank).commit();
        for (String next : new String[] {LEFT, bank}) {
            a.clear();
            a.window(APP, "Dialog", new Rect(40, 100, 280, 300), null);
            taskbar();
            JSONObject screen = dispatch("get_tree", args("settle", "none"), 120, () -> {
                a.clear();
                a.app("Next", Node.of(next, "FrameLayout", 0, 0, 320, 470).add(button(next, "Sunday", 20, 20)));
            }).getJSONObject("screen");
            if (next.equals(bank)) {
                assertEquals(screen.toString(), "blocked_app", screen.optString("error"));
            } else {
                assertTrue(screen.toString(), screen.getString("tree").contains("Sunday"));
                assertEquals(screen.toString(), LEFT, screen.getString("package"));
                assertEquals(screen.toString(), "Next", screen.getJSONArray("windows").getJSONObject(0).optString("title"));
            }
        }
    }

    @Test public void aWaitForSomethingToGoDoesNotOutlastTheWindowItWasIn() throws Exception {
        AccessibilityWindowInfo dialog = window(APP, LEFT, new Rect(40, 100, 280, 300), button(LEFT, "Deleting", 60, 120));
        window(APP, RIGHT, new Rect(0, 0, 320, 470), button(RIGHT, "Other", 170, 20));
        long at = SystemClock.uptimeMillis();
        JSONObject r = dispatch("wait", args("text", "Deleting", "gone", true, "window", "floating", "timeout_ms", 6000), 300, () -> {
            a.clear();
            a.app("Files", Node.of(RIGHT, "FrameLayout", 0, 0, 320, 470).add(button(RIGHT, "Other", 170, 20)));
        });
        assertEquals(r.toString(), "window_not_found", r.optString("error_code"));
        assertTrue("" + (SystemClock.uptimeMillis() - at), SystemClock.uptimeMillis() - at < 2500);
    }

    // ------------------------------------------------ a panel that opens

    @Test public void theAnswerWaitsForThePanel() throws Exception {
        for (String panel : new String[] {"quick_settings", "notifications"}) {
            a.clear();
            // What Android gives until then: the app that is hidden already.
            a.app("Home", Node.of(HOME, "FrameLayout", 0, 0, 320, 470));
            Node shade = Node.of(UI, "FrameLayout", 0, 0, 320, 470);
            JSONObject r = dispatch("global_action", args("action", panel), 900, () -> {
                a.clear();
                AccessibilityWindowInfo w = a.window(SYSTEM, "Shade", new Rect(0, 0, 320, 470),
                        shade.add(button(UI, "Internet", 20, 20)));
                shadowOf(w).setActive(true);
                shadowOf(a.service).setRootInActiveWindow(shade.info);
            });
            assertEquals(r.toString(), "sent", r.optString("outcome"));
            assertTrue(r.toString(), r.getJSONObject("screen").getString("tree").contains("Internet"));
        }
    }

    @Test public void aPanelThatNeverOpensDoesNotHoldTheAnswerForLong() throws Exception {
        a.app("Kiosk", Node.of(LEFT, "FrameLayout", 0, 0, 320, 470).add(button(LEFT, "Pay", 20, 20)));
        long at = SystemClock.uptimeMillis();
        JSONObject r = dispatch("global_action", args("action", "notifications"));
        assertTrue(r.toString(), r.getJSONObject("screen").getString("tree").contains("Pay"));
        assertTrue("" + (SystemClock.uptimeMillis() - at), SystemClock.uptimeMillis() - at < 5500);
        at = SystemClock.uptimeMillis();
        dispatch("global_action", args("action", "notifications", "return_tree", false));
        assertTrue("nobody asked for the screen", SystemClock.uptimeMillis() - at < 1000);
        assertEquals(2, shadowOf(a.service).getGlobalActionsPerformed().stream()
                .filter(x -> x == AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS).count());
    }

    // ------------------------------------------------ the divider

    private int gestures() {
        return shadowOf(a.service).getGesturesDispatched().size();
    }

    @Test public void aDragFromTheDividerMayEndAnywhere() throws Exception {
        // It ends under a bar of the system, which is where the edge of the screen is.
        window(SYSTEM, UI, new Rect(300, 0, 320, 470));
        divider(158);
        window(APP, LEFT, LEFT_HALF, button(LEFT, "Go", 20, 20));
        window(APP, RIGHT, RIGHT_HALF, button(RIGHT, "Other", 170, 20));
        for (int hold : new int[] {0, 60}) {
            int before = gestures();
            JSONObject r = dispatch("drag", args("x1", 160, "y1", 200, "x2", 318, "y2", 200, "hold_ms", hold,
                    "return_tree", false), 0, () -> { });
            assertEquals(r.toString(), "sent", r.optString("outcome"));
            assertEquals("Android takes a quick one for a throw", 2000, r.getInt("duration_ms"));
            assertTrue(gestures() > before);
        }
        // Everything else about it stays as it was.
        int before = gestures();
        for (JSONObject p : new JSONObject[] {
                args("x1", 100, "y1", 200, "x2", 318, "y2", 200),
                args("x1", 100, "y1", 200, "x2", 160, "y2", 200),
                args("x1", 0, "y1", 200, "x2", 160, "y2", 200, "window", "left", "coord_space", "screen")}) {
            JSONObject r = dispatch("drag", p.put("return_tree", false), 0, () -> { });
            assertTrue(r.toString(), "obscured".equals(r.optString("error_code"))
                    || "out_of_bounds".equals(r.optString("error_code")));
            assertEquals(r.toString(), "not_sent", r.optString("outcome"));
        }
        JSONObject tap = dispatch("click", args("x", 160, "y", 200, "return_tree", false), 0, () -> { });
        assertEquals(tap.toString(), "obscured", tap.optString("error_code"));
        assertEquals("divider", tap.getJSONObject("covered_by").getString("type"));
        assertFalse("the server says how to move it", tap.has("hint"));
        assertEquals(before, gestures());
        // Named, it is still the divider.
        JSONObject r = dispatch("drag", args("x1", 160, "y1", 200, "x2", 300, "y2", 200, "hold_ms", 0, "return_tree", false,
                "window", new JSONObject().put("id", tap.getJSONObject("covered_by").getInt("id")), "coord_space", "screen"), 0, () -> { });
        assertEquals(r.toString(), "sent", r.optString("outcome"));
        assertEquals(2000, r.getInt("duration_ms"));
    }

    /** The apps take their new places a while after the finger has left it: the answer showed the split screen as it was. */
    @Test public void aDragOfTheDividerWaitsForTheNewPlaces() throws Exception {
        for (Object settle : new Object[] {null, "fast", "none"}) {
            for (boolean moves : new boolean[] {true, false}) {
                a.clear();
                divider(158);
                window(APP, RIGHT, RIGHT_HALF, button(RIGHT, "Other", 170, 20));
                front(window(APP, LEFT, LEFT_HALF, button(LEFT, "Go", 20, 20)));
                int before = gestures(), late = "fast".equals(settle) ? 800 : 1700;
                long[] lifted = {0};
                boolean[] done = {!moves};
                onTick = () -> {
                    if (gestures() == before || done[0]) return;
                    if (lifted[0] == 0) lifted[0] = SystemClock.uptimeMillis();
                    if (SystemClock.uptimeMillis() - lifted[0] < late) return;
                    done[0] = true;
                    a.clear();
                    front(window(APP, LEFT, new Rect(0, 0, 320, 470), button(LEFT, "Go", 20, 20)));
                };
                JSONObject p = args("x1", 160, "y1", 200, "x2", 318, "y2", 200, "hold_ms", 0, "duration_ms", 600);
                if (settle != null) p.put("settle", settle);
                long at = SystemClock.uptimeMillis();
                JSONObject r = dispatch("drag", p, 0, () -> { });
                long took = SystemClock.uptimeMillis() - at;
                onTick = null;
                String what = settle + ", " + moves + ", " + took + " ms: " + r;
                assertEquals(what, "sent", r.optString("outcome"));
                if ("none".equals(settle)) {
                    assertTrue(what, took < 700);
                    continue;
                }
                int apps = 0;
                JSONArray ws = r.getJSONObject("screen").getJSONArray("windows");
                for (int i = 0; i < ws.length(); i++) if ("app".equals(ws.getJSONObject(i).getString("type"))) apps++;
                assertEquals(what, moves ? 1 : 2, apps);
                assertFalse(what, moves && r.optBoolean("tree_unchanged"));
            }
        }
    }

    /** The handle of a pop-up window is a small window of the system over it, and moving the pop-up goes far beyond that. */
    @Test public void aPopUpWindowIsMovedByItsHandle() throws Exception {
        int handle = window(SYSTEM, UI, new Rect(130, 100, 190, 115)).getId();
        window(APP, LEFT, new Rect(60, 100, 260, 400), button(LEFT, "Go", 80, 200));
        window(APP, HOME, new Rect(0, 0, 320, 470));
        JSONObject p = args("x1", 160, "y1", 108, "x2", 200, "y2", 200, "hold_ms", 0, "return_tree", false);
        for (String action : new String[] {"drag", "click"}) {
            JSONObject r = dispatch(action, action.equals("drag") ? p : args("x", 160, "y", 108), 0, () -> { });
            assertEquals(r.toString(), "obscured", r.optString("error_code"));
            assertTrue(r.toString(), r.optString("hint").contains("window:{\"id\":" + handle + "}"));
        }
        for (int hold : new int[] {0, 60}) {
            int before = gestures();
            JSONObject r = dispatch("drag", args("x1", 160, "y1", 108, "x2", 200, "y2", 200, "hold_ms", hold, "return_tree", false,
                    "window", args("id", handle)), 0, () -> { });
            assertEquals(r.toString(), "sent", r.optString("outcome"));
            r = dispatch("drag", args("x1", 30, "y1", 8, "x2", 70, "y2", 100, "hold_ms", hold, "return_tree", false,
                    "coord_space", "window", "window", args("id", handle)), 0, () -> { });
            assertEquals(r.toString(), "sent", r.optString("outcome"));
            assertEquals(r.toString(), "[160,108,200,200]", "[" + r.get("x1") + "," + r.get("y1") + "," + r.get("x2") + "," + r.get("y2") + "]");
            assertTrue(gestures() > before);
        }
        // It starts in that window, and ends on the screen.
        for (int[] at : new int[][] {{100, 200, 160, 108}, {160, 108, 400, 200}}) {
            JSONObject r = dispatch("drag", args("x1", at[0], "y1", at[1], "x2", at[2], "y2", at[3], "return_tree", false,
                    "window", args("id", handle)), 0, () -> { });
            assertEquals(r.toString(), "out_of_bounds", r.optString("error_code"));
        }
    }

    /** A divider without content is still no shortcut bar that a touch passes through. */
    @Test public void aTapOnADividerWithoutContentIsRefused() throws Exception {
        a.window(AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER, "", new Rect(158, 0, 162, 470), null);
        window(APP, LEFT, new Rect(0, 0, 320, 470), button(LEFT, "Go", 20, 20));
        JSONObject tap = dispatch("click", args("x", 160, "y", 200, "return_tree", false), 0, () -> { });
        assertEquals(tap.toString(), "obscured", tap.optString("error_code"));
        assertEquals("sent", dispatch("drag", args("x1", 160, "y1", 200, "x2", 5, "y2", 200, "hold_ms", 0,
                "return_tree", false), 0, () -> { }).optString("outcome"));
    }

    // ------------------------------------------------ the taskbar

    @Test public void aTouchOnAControlUnderTheTaskbarIsRefused() throws Exception {
        String wallet = "com.example.wallet";
        for (String owner : new String[] {HOME, wallet}) {
            for (String app : new String[] {LEFT, HOME}) {
                a.clear();
                window(SYSTEM, owner, new Rect(0, 440, 320, 470));
                a.app("App", Node.of(app, "FrameLayout", 0, 0, 320, 470).add(button(app, "Send", 20, 430)));
                String what = owner + " over " + app + ": ";
                boolean refused = owner.equals(HOME) && app.equals(LEFT);
                JSONObject r = dispatch("click", args("text", "Send", "double_click", true, "return_tree", false), 0, () -> { });
                assertEquals(what + r, refused ? "not_sent" : "sent", r.optString("outcome"));
                assertEquals(what + r, refused ? "obscured" : "", r.optString("error_code"));
                // Coordinates mean what is there, whatever it is.
                r = dispatch("click", args("x", 50, "y", 450, "return_tree", false), 0, () -> { });
                assertEquals(what + r, "sent", r.optString("outcome"));
            }
        }
    }

    // ------------------------------------------------ parts of the screen

    @Test public void theLargeAppOfAnUnevenSplitHasItsSide() throws Exception {
        for (boolean left : new boolean[] {true, false}) {
            a.clear();
            Rect large = left ? new Rect(0, 0, 288, 470) : new Rect(32, 0, 320, 470);
            Rect small = left ? new Rect(292, 0, 320, 470) : new Rect(0, 0, 28, 470);
            window(APP, LEFT, large, button(LEFT, "Large", 100, 20));
            window(APP, RIGHT, small, Node.of(RIGHT, "Button", small.left, 20, small.right, 60).text("Small").click());
            assertEquals("window_not_found", dispatch("get_tree", args("window", left ? "left" : "right"))
                    .optString("error_code"));
            divider(left ? 288 : 28);
            for (String name : new String[] {left ? "left" : "right", "full"}) {
                JSONObject r = dispatch("get_tree", args("window", name));
                assertTrue(name + r, r.has("screen") && r.getJSONObject("screen").getString("tree").contains("Large"));
            }
            assertTrue(dispatch("get_tree", args("window", left ? "right" : "left")).getJSONObject("screen")
                    .getString("tree").contains("Small"));
        }
        // A window over the whole split is in neither half.
        a.clear();
        window(APP, LEFT, new Rect(0, 0, 320, 470), button(LEFT, "All", 100, 20));
        divider(158);
        assertEquals("window_not_found", dispatch("get_tree", args("window", "left")).optString("error_code"));
    }

    @Test public void aHandleOfTheSystemDoesNotCompeteWithADialog() throws Exception {
        Rect handle = new Rect(50, 0, 110, 12), dialog = new Rect(20, 150, 140, 300);
        window(APP, UI, handle, button(UI, "Handle", 50, 0));
        window(APP, RIGHT, RIGHT_HALF, button(RIGHT, "Other", 170, 20));
        divider(158);
        // Alone it is what is there: the system has dialogs of its own.
        assertTrue(dispatch("get_tree", args("window", "left")).getJSONObject("screen").getString("tree").contains("Handle"));
        window(APP, LEFT, dialog, button(LEFT, "Cancel", 30, 240));
        JSONObject r = dispatch("get_tree", args("window", "left"));
        assertTrue(r.toString(), r.has("screen") && r.getJSONObject("screen").getString("tree").contains("Cancel"));
    }

    /** "Wi-Fi | On" is how a tree shows a row. Looking for it, too, waits for a screen that has nothing in it so far. */
    @Test public void aWaitForAWholeRowOutlastsAScreenWithoutContent() throws Exception {
        for (String text : new String[] {"Wi-Fi", "Wi-Fi | On"}) {
            a.clear();
            a.window(APP, "Settings", new Rect(0, 0, 320, 470), null);
            JSONObject r = dispatch("wait", args("text", text, "return_tree", false), 700, () -> {
                a.clear();
                Node row = Node.of(LEFT, "LinearLayout", 0, 40, 320, 100).click()
                        .add(Node.of(LEFT, "TextView", 0, 40, 320, 70).text("Wi-Fi"), Node.of(LEFT, "TextView", 0, 70, 320, 100).text("On"));
                a.app("Settings", Node.of(LEFT, "FrameLayout", 0, 0, 320, 470).add(row));
            });
            assertTrue(text + ": " + r, r.optBoolean("matched"));
        }
    }

    @Test public void aWaitForAWholeRowSaysThatTheScreenIsDark() throws Exception {
        android.os.PowerManager power = TestApp.app().getSystemService(android.os.PowerManager.class);
        shadowOf(power).setIsInteractive(false);
        try {
            for (String text : new String[] {"Wi-Fi", "Wi-Fi | On"}) {
                JSONObject r = dispatch("wait", args("text", text, "timeout_ms", 500));
                assertEquals(text + ": " + r, "screen_off", r.optString("error_code"));
            }
        } finally {
            shadowOf(power).setIsInteractive(true);
        }
    }
}
