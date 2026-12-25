package me.hyunseob.droidpod;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.app.KeyguardManager;
import android.graphics.Rect;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.time.Duration;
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
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.util.ReflectionHelpers;

/**
 * Which window a `window` argument means, and what an answer says about it:
 * windows that close under an input, dialogs in one half of a split screen, an
 * app open twice, and what belongs to the named window rather than to the one
 * touched last.
 */
@RunWith(RobolectricTestRunner.class)
public class WindowTargetTest {
    private static final int APP = AccessibilityWindowInfo.TYPE_APPLICATION;
    private static final String LEFT = "com.example.left", RIGHT = "com.example.right";
    private final Rect leftHalf = new Rect(0, 0, 158, 470), rightHalf = new Rect(162, 0, 320, 470);
    private A11y a;
    private RpcDispatcher rpc;
    private Thread clock;

    @Before public void setup() {
        TestApp.reset();
        A11y.reset();
        a = new A11y();
        PhoneAccessibilityService.instance = a.service;
        rpc = new RpcDispatcher(a.service);
        // Waiting for the screen to settle needs a clock that runs.
        clock = new Thread(() -> {
            long at = System.nanoTime();
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    Thread.sleep(5);
                } catch (InterruptedException e) {
                    return;
                }
                long t = System.nanoTime();
                ShadowSystemClock.advanceBy(Duration.ofNanos(t - at));
                at = t;
            }
        });
        clock.start();
    }

    @After public void stopClock() throws Exception {
        clock.interrupt();
        clock.join();
    }

    private JSONObject dispatch(String action, JSONObject params) {
        return rpc.dispatch(action, params, SystemClock.uptimeMillis() + 10_000, "test", 0);
    }

    private static JSONObject args(Object... pairs) throws Exception {
        JSONObject o = new JSONObject();
        for (int i = 0; i < pairs.length; i += 2) o.put((String) pairs[i], pairs[i + 1]);
        return o;
    }

    private static Node root(String pkg, Rect r, Node... kids) {
        return Node.of(pkg, "FrameLayout", r.left, r.top, r.right, r.bottom).add(kids);
    }

    private static Node button(String pkg, String text, int left, int top) {
        return Node.of(pkg, "Button", left, top, left + 60, top + 40).text(text).click();
    }

    private static void onClick(Node n, Runnable r) {
        shadowOf(n.info).setOnPerformActionListener((action, args) -> {
            r.run();
            return true;
        });
    }

    /** Makes w the window that was touched last. */
    private void touch(AccessibilityWindowInfo w) {
        for (AccessibilityWindowInfo o : a.service.getWindows()) {
            shadowOf(o).setActive(o == w);
            shadowOf(o).setFocused(o == w);
        }
        shadowOf(a.service).setRootInActiveWindow(w.getRoot());
    }

    private AccessibilityWindowInfo half(String pkg, Rect place, Node... kids) {
        return a.window(APP, pkg, place, root(pkg, place, kids));
    }

    private void divider() {
        a.window(AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER, "Divider", new Rect(158, 0, 162, 470), null);
    }

    // ------------------------------------------------ the input closes its window

    @Test public void aClickThatClosesItsDialogIsStillSent() throws Exception {
        String pkg = "com.example.shop";
        Node ok = button(pkg, "OK", 120, 260);
        AccessibilityWindowInfo dialog = a.window(APP, "Really buy?", new Rect(60, 180, 260, 320),
                root(pkg, new Rect(60, 180, 260, 320), ok));
        touch(dialog);
        onClick(ok, () -> {
            a.clear();
            a.app("Shop", root(pkg, new Rect(0, 0, 320, 470), button(pkg, "Bought", 20, 20)));
        });
        JSONObject res = dispatch("click", args("window", dialog.getId(), "text", "OK"));
        assertEquals(res.toString(), "sent", res.getString("outcome"));
        assertFalse(res.has("error_code"));
        assertTrue(res.getBoolean("window_gone"));
        assertTrue(res.getBoolean("window_changed"));
        assertFalse(res.getBoolean("app_changed"));
        JSONObject screen = res.getJSONObject("screen");
        assertTrue(screen.getString("tree"), screen.getString("tree").contains("Bought"));
        assertEquals("the screen names the window it is of", a.service.getWindows().get(0).getId(),
                screen.getJSONObject("window").getInt("id"));
        assertEquals("full", screen.getJSONObject("window").getString("slot"));
        JSONArray log = dispatch("status", new JSONObject()).getJSONArray("last_actions");
        assertEquals("sent", log.getJSONObject(log.length() - 1).getString("outcome"));
    }

    /** With a picture instead of the tree the answer still has to say of which window it can be. */
    @Test public void aPictureIsOfTheWindowThatIsThereNow() throws Exception {
        String pkg = "com.example.shop";
        for (boolean picture : new boolean[] {true, false}) {
            a.clear();
            Node ok = button(pkg, "OK", 120, 260);
            AccessibilityWindowInfo dialog = a.window(APP, "Really buy?", new Rect(60, 180, 260, 320),
                    root(pkg, new Rect(60, 180, 260, 320), ok));
            touch(dialog);
            onClick(ok, () -> {
                a.clear();
                a.app("Shop", root(pkg, new Rect(0, 0, 320, 470), button(pkg, "Bought", 20, 20)));
            });
            JSONObject res = dispatch("click", args("window", dialog.getId(), "text", "OK",
                    "return_tree", false, "return_screenshot", picture));
            assertEquals(res.toString(), "sent", res.getString("outcome"));
            assertEquals(picture, res.optBoolean("window_gone"));
            assertEquals(picture, res.has("window"));
            if (picture) assertEquals(a.service.getWindows().get(0).getId(), res.getJSONObject("window").getInt("id"));
            assertFalse(res.has("screen"));
        }
    }

    /** The answer names the window the picture is of, also without settling. Gone is only what the caller's own name no longer finds. */
    @Test public void aPictureGoesByTheNameOfTheCaller() throws Exception {
        for (String settle : new String[] {"fast", "none"}) {
            for (String by : new String[] {"slot", "package", "id"}) {
                a.clear();
                Node more = button(LEFT, "More", 20, 20);
                AccessibilityWindowInfo page = half(LEFT, leftHalf, more);
                half(RIGHT, rightHalf, button(RIGHT, "Other", 170, 20));
                divider();
                touch(page);
                AccessibilityWindowInfo[] next = {null};
                onClick(more, () -> {
                    a.clear();
                    next[0] = half(LEFT, leftHalf, button(LEFT, "Next page", 20, 20));
                    half(RIGHT, rightHalf, button(RIGHT, "Other", 170, 20));
                    divider();
                });
                Object window = by.equals("slot") ? "left" : by.equals("package") ? LEFT : page.getId();
                JSONObject res = dispatch("click", args("window", window, "text", "More", "settle", settle,
                        "return_tree", false, "return_screenshot", true));
                String what = settle + " by " + by + ": " + res;
                assertEquals(what, "sent", res.getString("outcome"));
                assertEquals(what, by.equals("id"), res.optBoolean("window_gone"));
                JSONObject now = res.getJSONObject("window");
                assertEquals(what, next[0].getId(), now.getInt("id"));
                assertEquals(what, "left", now.getString("slot"));
                assertEquals(what, LEFT, now.getString("package"));
                assertTrue(what, now.has("bounds"));
            }
        }
    }

    /** Android empties a closing window before it takes it off the list. tsfunnel needs its app to find the next one. */
    @Test public void aClosingWindowKeepsTheNameOfItsApp() throws Exception {
        Node more = button(LEFT, "More", 20, 20);
        AccessibilityWindowInfo menu = half(LEFT, leftHalf, more);
        half(RIGHT, rightHalf, button(RIGHT, "Other", 170, 20));
        divider();
        touch(menu);
        onClick(more, () -> shadowOf(menu).setRoot(null));
        JSONObject res = dispatch("click", args("window", menu.getId(), "text", "More", "settle", "none",
                "return_tree", false, "return_screenshot", true));
        assertEquals(res.toString(), "sent", res.getString("outcome"));
        assertEquals(res.toString(), menu.getId(), res.getJSONObject("window").getInt("id"));
        assertEquals(res.toString(), LEFT, res.getJSONObject("window").optString("package"));
    }

    /** The split ends and its app fills the screen: "left" is no more, its window is, and is not called left. */
    @Test public void aWindowThatOnlyLostItsSlotIsNotGone() throws Exception {
        Node big = button(LEFT, "Big", 20, 20);
        AccessibilityWindowInfo w = half(LEFT, leftHalf, big);
        half(RIGHT, rightHalf, button(RIGHT, "Other", 170, 20));
        divider();
        touch(w);
        onClick(big, () -> {
            a.clear();
            shadowOf(w).setBoundsInScreen(new Rect(0, 0, 320, 470));
            shadowOf(a.service).setWindows(java.util.Collections.singletonList(w));
        });
        JSONObject res = dispatch("click", args("window", "left", "text", "Big", "return_tree", false, "return_screenshot", true));
        assertEquals(res.toString(), "sent", res.getString("outcome"));
        assertFalse(res.toString(), res.has("window_gone"));
        assertEquals(w.getId(), res.getJSONObject("window").getInt("id"));
        assertEquals("full", res.getJSONObject("window").getString("slot"));
    }

    @Test public void aMenuInTheCornerTakesThePlaceOfItsApp() throws Exception {
        Node more = button(LEFT, "More", 90, 10);
        AccessibilityWindowInfo left = half(LEFT, leftHalf, more);
        half(RIGHT, rightHalf, button(RIGHT, "Other", 170, 20));
        divider();
        touch(left);
        onClick(more, () -> {
            a.clear();
            Rect corner = new Rect(70, 10, 158, 120);
            AccessibilityWindowInfo menu = a.window(APP, "", corner, root(LEFT, corner, button(LEFT, "Settings", 80, 20)));
            half(RIGHT, rightHalf, button(RIGHT, "Other", 170, 20));
            divider();
            touch(menu);
        });
        JSONObject res = dispatch("click", args("window", left.getId(), "text", "More"));
        assertEquals(res.toString(), "sent", res.getString("outcome"));
        assertTrue(res.getBoolean("window_gone"));
        String tree = res.getJSONObject("screen").getString("tree");
        assertTrue(tree, tree.contains("Settings") && !tree.contains("Other"));
    }

    @Test public void anotherAppInItsPlaceIsOnlyListed() throws Exception {
        Node share = button(LEFT, "Share", 20, 20);
        AccessibilityWindowInfo w = a.app("Left", root(LEFT, new Rect(0, 0, 320, 470), share));
        onClick(share, () -> {
            a.clear();
            a.app("Right", root(RIGHT, new Rect(0, 0, 320, 470), button(RIGHT, "Private", 20, 20)));
        });
        for (Object window : new Object[] {LEFT, w.getId()}) {
            a.clear();
            w = a.app("Left", root(LEFT, new Rect(0, 0, 320, 470), share));
            JSONObject res = dispatch("click", args("window", window instanceof String ? window : w.getId(), "text", "Share"));
            assertEquals(res.toString(), "sent", res.getString("outcome"));
            assertFalse(res.has("error_code"));
            assertTrue(res.getBoolean("window_gone"));
            assertTrue(res.getBoolean("app_changed"));
            assertFalse("the other app was not asked for", res.has("screen"));
            assertEquals(RIGHT, res.getJSONArray("windows").getJSONObject(0).getString("package"));
        }
    }

    /** The click opens a second window of the app beside the first: the name fits both, the window is still there. */
    @Test public void aWindowThatIsStillThereIsShownWhenItsNameFitsTwo() throws Exception {
        Node open = button(LEFT, "Open", 20, 20);
        AccessibilityWindowInfo left = half(LEFT, leftHalf, open);
        touch(left);
        onClick(open, () -> {
            half(LEFT, rightHalf, button(LEFT, "Second", 170, 20));
            divider();
        });
        JSONObject res = dispatch("click", args("window", LEFT, "text", "Open"));
        assertEquals(res.toString(), "sent", res.getString("outcome"));
        assertFalse(res.has("window_gone"));
        assertEquals(left.getId(), res.getJSONObject("screen").getJSONObject("window").getInt("id"));
    }

    @Test public void aScrollThatClosesItsWindowIsStillSent() throws Exception {
        Node list = Node.of(LEFT, "RecyclerView", 60, 180, 260, 320).scroll().add(button(LEFT, "Row", 70, 190));
        list.info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
        Rect sheet = new Rect(60, 180, 260, 320);
        for (String until : new String[] {null, "Nowhere"}) {
            a.clear();
            AccessibilityWindowInfo w = a.window(APP, "Sheet", sheet, root(LEFT, sheet, list));
            touch(w);
            onClick(list, () -> {
                a.clear();
                a.app("Left", root(LEFT, new Rect(0, 0, 320, 470), button(LEFT, "Below", 20, 20)));
            });
            JSONObject p = args("window", w.getId(), "direction", "down");
            if (until != null) p.put("until_text", until);
            JSONObject res = dispatch("scroll", p);
            assertEquals(res.toString(), "sent", res.getString("outcome"));
            assertEquals(1, res.getInt("scrolls"));
            assertEquals("window_not_found", res.getString("stopped_by"));
            assertFalse(res.has("error_code"));
            assertTrue(res.getBoolean("window_gone"));
            assertTrue(res.getJSONObject("screen").getString("tree").contains("Below"));
        }
    }

    @Test public void aDarkScreenIsNoMissingWindow() throws Exception {
        AccessibilityWindowInfo left = half(LEFT, leftHalf, button(LEFT, "Track", 20, 20));
        half(RIGHT, rightHalf, button(RIGHT, "Other", 170, 20));
        PowerManager power = a.service.getSystemService(PowerManager.class);
        shadowOf(power).setIsInteractive(false);
        try {
            for (Object name : new Object[] {"top", "com.example.gone", 99999}) {
                JSONObject r = dispatch("get_tree", args("window", name));
                assertEquals(r.toString(), "screen_off", r.getString("error_code"));
            }
            // Listed, but Android gives nothing of what is in it.
            shadowOf(left).setRoot(null);
            assertEquals("screen_off", dispatch("get_tree", args("window", left.getId())).getString("error_code"));
        } finally {
            shadowOf(power).setIsInteractive(true);
        }
        assertEquals("window_not_found", dispatch("get_tree", args("window", "top")).getString("error_code"));
    }

    // ------------------------------------------------ a dialog in one half

    @Test public void aDialogAnswersToTheHalfOfItsApp() throws Exception {
        Rect place = new Rect(20, 150, 140, 300);
        Node cancel = button(LEFT, "Cancel", 30, 240);
        AccessibilityWindowInfo dialog = a.window(APP, "Pick a time", place, root(LEFT, place, cancel));
        half(RIGHT, rightHalf, button(RIGHT, "Other", 170, 20));
        // Without a divider this is a dialog over the whole screen.
        assertEquals("window_not_found", dispatch("get_tree", args("window", "left")).getString("error_code"));
        divider();
        JSONObject screen = dispatch("get_tree", args("window", "left")).getJSONObject("screen");
        assertTrue(screen.getString("tree"), screen.getString("tree").contains("Cancel"));
        assertEquals(dialog.getId(), screen.getJSONObject("window").getInt("id"));
        assertEquals("the name that was asked for", "left", screen.getJSONObject("window").getString("slot"));
        assertEquals("left", dispatch("get_tree", args("window", args("slot", "left", "package", LEFT)))
                .getJSONObject("screen").getJSONObject("window").getString("slot"));
        assertEquals("floating", dispatch("get_tree", args("window", "floating"))
                .getJSONObject("screen").getJSONObject("window").getString("slot"));
        assertEquals("window_not_found", dispatch("get_tree", args("window", "top")).getString("error_code"));
        assertEquals("window_not_found", dispatch("get_tree", args("window", args("slot", "left", "package", RIGHT)))
                .getString("error_code"));

        boolean[] clicked = {false};
        onClick(cancel, () -> clicked[0] = true);
        JSONObject res = dispatch("click", args("window", "left", "text", "Cancel"));
        assertEquals(res.toString(), "sent", res.getString("outcome"));
        assertTrue(clicked[0]);
    }

    @Test public void theTopmostOfOneAppAnswersAndTwoAppsAreAmbiguous() throws Exception {
        Rect menu = new Rect(80, 160, 150, 260), dialog = new Rect(20, 150, 140, 300);
        a.window(APP, "Menu", menu, root(LEFT, menu, button(LEFT, "Copy", 85, 170)));
        a.window(APP, "Dialog", dialog, root(LEFT, dialog, button(LEFT, "Cancel", 30, 240)));
        half(RIGHT, rightHalf, button(RIGHT, "Other", 170, 20));
        divider();
        String tree = dispatch("get_tree", args("window", "left")).getJSONObject("screen").getString("tree");
        assertTrue(tree, tree.contains("Copy") && !tree.contains("Cancel"));

        Rect popUp = new Rect(30, 180, 130, 280);
        a.window(APP, "Pop-up", popUp, root("com.example.popup", popUp, button("com.example.popup", "Hi", 40, 190)));
        JSONObject res = dispatch("get_tree", args("window", "left"));
        assertEquals("ambiguous_window", res.getString("error_code"));
        assertEquals(2, res.getJSONArray("candidates").length());
    }

    // ------------------------------------------------ where the names lead on a Galaxy Z Fold6

    private static final String THIRD = "com.example.third", OWNER = "com.example.owner";

    private void over(String pkg, int l, int t, int r, int b) {
        AccessibilityWindowInfo w = half(pkg, new Rect(l, t, r, b), Node.of(pkg, "EditText", l + 5, t + 5, r - 5, b - 5).edit());
        shadowOf(w).setFocused(true);
        shadowOf(w).setActive(true);
    }

    private void divider(int l, int t, int r, int b) {
        a.window(AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER, "Divider", new Rect(l, t, r, b), null);
    }

    private final java.util.List<String> wrong = new java.util.ArrayList<>();

    /** Asks for a window by each name. Pairs of a name and the app it leads to, or the error. */
    private void lead(String at, String... pairs) throws Exception {
        for (int i = 0; i < pairs.length; i += 2) {
            // The table has hundreds of names that lead nowhere; a call would wait 0.8 s for each.
            JSONObject res = dispatch("get_tree", args("window", pairs[i], "settle", "none", "_no_wait", true));
            String got = res.has("error_code") ? res.getString("error_code")
                    : res.getJSONObject("screen").getJSONObject("window").getString("package");
            if (!pairs[i + 1].equals(got)) wrong.add(pairs[i] + " leads to " + got + ": " + at);
        }
    }

    private String slots() throws Exception {
        JSONArray ws = dispatch("status", args()).getJSONArray("windows");
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < ws.length(); i++) if (ws.getJSONObject(i).has("slot")) out.append(ws.getJSONObject(i).getString("slot")).append(' ');
        return out.toString().trim();
    }

    /** Every split of two apps on a screen of w x h, with bars of these heights and what may lie over a half. */
    private void splitsOf(int w, int h, int top, int bottom) throws Exception {
        for (boolean beside : new boolean[] {true, false}) {
            String first = beside ? "left" : "top", second = beside ? "right" : "bottom", no = "window_not_found";
            String[] others = beside ? new String[] {"top", no, "bottom", no} : new String[] {"left", no, "right", no};
            for (int percent : new int[] {10, 30, 50, 60, 70, 80, 90}) {
                for (boolean bars : new boolean[] {false, true}) {
                    int t = bars ? top : 0, b = bars ? h - bottom : h, x = w * percent / 100, y = h * percent / 100;
                    Rect one = beside ? new Rect(0, t, x - 13, b) : new Rect(0, t, w, y - 13);
                    Rect two = beside ? new Rect(x + 13, t, w, b) : new Rect(0, y + 13, w, b);
                    if (one.isEmpty() || two.isEmpty()) continue;
                    String at = one + " and " + two;
                    Runnable split = () -> {
                        half(LEFT, one, button(LEFT, "One", one.left + 5, one.top + 5));
                        half(RIGHT, two, button(RIGHT, "Two", two.left + 5, two.top + 5));
                        if (beside) divider(x - 13, 0, x + 13, h);
                        else divider(0, y - 13, w, y + 13);
                    };
                    a.clear();
                    split.run();
                    lead(at, first, LEFT, second, RIGHT, LEFT, LEFT, RIGHT, RIGHT);
                    lead(at, others);
                    if (slots().contains("floating")) wrong.add(slots() + ": " + at);

                    // The owner's pop-up window over the second half, which has the focus: any height, with some room around it.
                    int cx = two.centerX(), cy = two.centerY();
                    for (int high : new int[] {40, 62, 75, 85, 96}) {
                        int pw = Math.min(w, h) * 45 / 100, ph = h * high / 100;
                        int l = Math.max(4, Math.min(w - pw - 4, cx - pw / 2)), pt = Math.max(4, Math.min(h - ph - 4, cy - ph / 2));
                        a.clear();
                        over(OWNER, l, pt, l + pw, pt + ph);
                        split.run();
                        String popUp = "pop-up window of " + high + "% over " + at;
                        lead(popUp, first, LEFT, second, RIGHT, "floating", OWNER, OWNER, OWNER);
                    }
                    // While an app shows a dialog or a sheet, Android lists that instead of its window.
                    for (int part : new int[] {30, 45, 60, 80, 95}) {
                        int dw = two.width() * part / 100, dh = two.height() * part / 100;
                        for (Rect d : new Rect[] {new Rect(cx - dw / 2, cy - dh / 2, cx + dw / 2, cy + dh / 2),
                                new Rect(two.left, two.bottom - dh, two.right, two.bottom)}) {
                            if (d.width() < 20 || d.height() < 20) continue;
                            a.clear();
                            over(RIGHT, d.left, d.top, d.right, d.bottom);
                            half(LEFT, one, button(LEFT, "One", one.left + 5, one.top + 5));
                            if (beside) divider(x - 13, 0, x + 13, h);
                            else divider(0, y - 13, w, y + 13);
                            lead("dialog " + d + " in the second of " + at, first, LEFT, second, RIGHT);
                            // Also when Android lists the window below as well.
                            a.clear();
                            over(RIGHT, d.left, d.top, d.right, d.bottom);
                            split.run();
                            lead("dialog " + d + " over the second of " + at, first, LEFT, second, RIGHT, RIGHT, RIGHT);
                        }
                    }
                }
            }
        }
        assertEquals("", String.join("\n", wrong));
    }

    /** What an agent types into "right" does not go to the app the owner has in a pop-up window over it. */
    @Test @Config(qualifiers = "w1856dp-h2160dp-mdpi") public void aTallPopUpWindowDoesNotTakeTheNameOfTheHalfBelow() throws Exception {
        android.content.ComponentName main = new android.content.ComponentName(OWNER, OWNER + ".Main");
        android.content.IntentFilter icon = new android.content.IntentFilter(android.content.Intent.ACTION_MAIN);
        icon.addCategory(android.content.Intent.CATEGORY_LAUNCHER);
        shadowOf(TestApp.app().getPackageManager()).addActivityIfNotPresent(main);
        shadowOf(TestApp.app().getPackageManager()).addIntentFilterForActivity(main, icon);
        Rect popUp = new Rect(1000, 300, 1700, 1900), left = new Rect(0, 0, 917, 2160), right = new Rect(939, 0, 1856, 2160);
        java.util.List<String> typed = new java.util.ArrayList<>();
        java.util.function.BiFunction<String, Rect, Node> field = (pkg, r) -> {
            Node n = Node.of(pkg, "EditText", r.left + 50, r.top + 100, r.left + 350, r.top + 180).edit();
            shadowOf(n.info).setOnPerformActionListener((action, args) -> {
                if (action == AccessibilityNodeInfo.ACTION_SET_TEXT) typed.add(pkg);
                return true;
            });
            return n;
        };
        AccessibilityWindowInfo owners = half(OWNER, popUp, field.apply(OWNER, popUp));
        half(LEFT, left, field.apply(LEFT, left));
        half(RIGHT, right, field.apply(RIGHT, right));
        divider(917, 0, 939, 2160);
        touch(owners);
        assertEquals("floating left right", slots());
        JSONObject res = dispatch("type", args("window", "right", "target", args("editable", true), "text", "hello", "return_tree", false));
        assertEquals(res.toString(), "[" + RIGHT + "]", typed.toString());
        JSONObject same = dispatch("same_window", args("window", OWNER, "others", new JSONArray().put("right").put(RIGHT).put("left").put("floating")));
        assertEquals("[false,false,false,true]", same.getJSONArray("same").toString());

        // With only a dialog of the half's app under it, "right" fits both.
        a.clear();
        half(OWNER, popUp, field.apply(OWNER, popUp));
        Rect dialog = new Rect(1000, 800, 1800, 1300);
        half(RIGHT, dialog, field.apply(RIGHT, dialog));
        half(LEFT, left, field.apply(LEFT, left));
        divider(917, 0, 939, 2160);
        res = dispatch("get_tree", args("window", "right"));
        assertEquals(res.toString(), "ambiguous_window", res.getString("error_code"));
        assertEquals(2, res.getJSONArray("candidates").length());
    }

    /**
     * The keyboard moves two apps, one above the other, up as a whole. On the cover the lower one of a 30:70 split
     * then ends as close to the upper edge as a half beside a bar, and it has the focus.
     */
    private void movedByTheKeyboard(int w, int h) throws Exception {
        for (int percent : new int[] {20, 30, 50, 70}) {
            int y = h * percent / 100, up = Math.min(h * 38 / 100, (y - 13) * 7 / 10);
            Rect above = new Rect(0, -up, w, y - 13 - up), below = new Rect(0, y + 13 - up, w, h - up);
            a.clear();
            a.window(AccessibilityWindowInfo.TYPE_INPUT_METHOD, "Keyboard", new Rect(0, h - h * 38 / 100, w, h), null);
            over(RIGHT, below.left, below.top, below.right, below.bottom);
            half(LEFT, above, button(LEFT, "One", 5, 5));
            divider(w / 2 - 105, y - 63 - up, w / 2 + 105, y + 63 - up);
            String at = above + " and " + below;
            lead(at, "top", LEFT, "bottom", RIGHT, LEFT, LEFT, RIGHT, RIGHT, "floating", "window_not_found");
            if (!slots().equals("bottom top")) wrong.add(slots() + ": " + at);
        }
        assertEquals("", String.join("\n", wrong));
    }

    @Test @Config(qualifiers = "w968dp-h2376dp-mdpi") public void theKeyboardMovesBothAppsOnTheCover() throws Exception {
        movedByTheKeyboard(968, 2376);
    }

    @Test @Config(qualifiers = "w1856dp-h2160dp-mdpi") public void theKeyboardMovesBothAppsUnfolded() throws Exception {
        movedByTheKeyboard(1856, 2160);
    }

    /** A divider as long as the split, or the short handle plain Android lists in its place. */
    private void divider(boolean handle, boolean upright, int at, int from, int to) {
        int thick = handle ? 63 : 13, a = handle ? (from + to) / 2 - 105 : from, b = handle ? (from + to) / 2 + 105 : to;
        if (upright) divider(at - thick, a, at + thick, b);
        else divider(a, at - thick, b, at + thick);
    }

    /** Three apps: one half and two quarters, whichever side is cut, with a dialog in each part in turn. */
    private void threeOn(int w, int h, int top, int bottom) throws Exception {
        String[] pkgs = {LEFT, RIGHT, THIRD};
        for (String whole : new String[] {"left", "right", "top", "bottom"}) {
            boolean beside = whole.equals("left") || whole.equals("right"), first = whole.equals("left") || whole.equals("top");
            for (int main : new int[] {30, 50, 70}) for (int cut : new int[] {30, 50, 70}) for (boolean bars : new boolean[] {false, true})
                    for (boolean handle : new boolean[] {false, true}) {
                int t = bars ? top : 0, b = bars ? h - bottom : h;
                int m = (beside ? w : h) * main / 100, c = (beside ? h : w) * cut / 100;
                Rect one = beside ? new Rect(first ? 0 : m + 13, t, first ? m - 13 : w, b) : new Rect(0, first ? t : m + 13, w, first ? m - 13 : b);
                Rect two = beside ? new Rect(first ? m + 13 : 0, t, first ? w : m - 13, c - 13) : new Rect(0, first ? m + 13 : t, c - 13, first ? b : m - 13);
                Rect three = beside ? new Rect(two.left, c + 13, two.right, b) : new Rect(c + 13, two.top, w, two.bottom);
                Rect[] parts = {one, two, three};
                String[] names = beside ? new String[] {whole, first ? "top_right" : "top_left", first ? "bottom_right" : "bottom_left"}
                        : new String[] {whole, first ? "bottom_left" : "top_left", first ? "bottom_right" : "top_right"};
                String cutHalf = beside ? first ? "right" : "left" : first ? "bottom" : "top";
                String at = java.util.Arrays.toString(parts) + (handle ? " with handles" : "");
                for (int dialog = -1; dialog < 3; dialog++) {
                    a.clear();
                    for (int i = 0; i < 3; i++) {
                        Rect r = new Rect(parts[i]);
                        if (i == dialog) r.inset(r.width() / 8, r.height() / 5);
                        half(pkgs[i], r, button(pkgs[i], "Go", r.left + 5, r.top + 5));
                    }
                    if (beside) {
                        divider(handle, true, m, handle ? t : 0, handle ? b : h);
                        divider(handle, false, c, two.left, two.right);
                    } else {
                        divider(handle, false, m, 0, w);
                        divider(handle, true, c, two.top, two.bottom);
                    }
                    lead("dialog in " + dialog + " of " + at, names[0], LEFT, names[1], RIGHT, names[2], THIRD, cutHalf, "window_not_found");
                    if (dialog < 0 && !slots().equals(String.join(" ", names))) wrong.add(slots() + " instead of " + String.join(" ", names) + ": " + at);
                }
            }
        }
        assertEquals("", String.join("\n", wrong));
    }

    @Test @Config(qualifiers = "w1856dp-h2160dp-mdpi") public void theNamesLeadToTheirAppsUnfolded() throws Exception {
        splitsOf(1856, 2160, 97, 157);
        threeOn(1856, 2160, 97, 157);
    }

    @Test @Config(qualifiers = "w2160dp-h1856dp-mdpi") public void theNamesLeadToTheirAppsUnfoldedAndTurned() throws Exception {
        splitsOf(2160, 1856, 97, 157);
        threeOn(2160, 1856, 97, 157);
    }

    @Test @Config(qualifiers = "w968dp-h2376dp-mdpi") public void theNamesLeadToTheirAppsOnTheCover() throws Exception {
        splitsOf(968, 2376, 110, 126);
    }

    @Test @Config(qualifiers = "w2376dp-h968dp-mdpi") public void theNamesLeadToTheirAppsOnTheTurnedCover() throws Exception {
        splitsOf(2376, 968, 74, 0);
    }

    // ------------------------------------------------ an app open twice

    @Test public void aPackageInBothHalvesIsAmbiguousWhereverTheFocusIs() throws Exception {
        AccessibilityWindowInfo left = half(LEFT, leftHalf, button(LEFT, "One", 20, 20));
        AccessibilityWindowInfo right = half(LEFT, rightHalf, button(LEFT, "Two", 170, 20));
        divider();
        for (AccessibilityWindowInfo touched : new AccessibilityWindowInfo[] {left, right}) {
            touch(touched);
            JSONObject res = dispatch("get_tree", args("window", LEFT));
            assertEquals(res.toString(), "ambiguous_window", res.getString("error_code"));
            assertEquals(2, res.getJSONArray("candidates").length());
        }
        assertTrue(dispatch("get_tree", args("window", args("package", LEFT, "slot", "right")))
                .getJSONObject("screen").getString("tree").contains("Two"));

        // Its dialog in one half hides that half's own window, but there are still two of it.
        a.clear();
        Rect place = new Rect(20, 150, 140, 300);
        AccessibilityWindowInfo dialog = a.window(APP, "Dialog", place, root(LEFT, place, button(LEFT, "OK", 30, 240)));
        half(LEFT, rightHalf, button(LEFT, "Two", 170, 20));
        divider();
        touch(dialog);
        assertEquals("ambiguous_window", dispatch("get_tree", args("window", LEFT)).getString("error_code"));
    }

    @Test public void aDialogOverItsOwnAppIsNotAmbiguous() throws Exception {
        Rect place = new Rect(20, 150, 140, 300);
        AccessibilityWindowInfo dialog = a.window(APP, "Dialog", place, root(LEFT, place, button(LEFT, "OK", 30, 240)));
        half(LEFT, leftHalf, button(LEFT, "Under", 20, 20));
        half(RIGHT, rightHalf, button(RIGHT, "Other", 170, 20));
        divider();
        touch(dialog);
        JSONObject screen = dispatch("get_tree", args("window", LEFT)).getJSONObject("screen");
        assertEquals(dialog.getId(), screen.getJSONObject("window").getInt("id"));
    }

    // ------------------------------------------------ what belongs to the named window

    private AccessibilityWindowInfo[] split() {
        AccessibilityWindowInfo[] w = {
                half(LEFT, leftHalf, button(LEFT, "Alpha", 20, 20)),
                half(RIGHT, rightHalf, button(RIGHT, "Beta", 170, 20))};
        divider();
        touch(w[0]);
        return w;
    }

    @Test public void whatFindReturnsInTheOtherHalfCanBeClicked() throws Exception {
        split();
        JSONObject found = dispatch("find", args("window", "right", "class", "Button"));
        assertEquals("the app of that window", RIGHT, found.getString("package"));
        int id = found.getJSONArray("matches").getJSONObject(0).getInt("node_id");
        JSONObject res = dispatch("click", args("node_id", id, "return_tree", false));
        assertEquals(res.toString(), "sent", res.getString("outcome"));

        found = dispatch("find", args("window", "right", "class", "Button"));
        id = found.getJSONArray("matches").getJSONObject(0).getInt("node_id");
        JSONObject again = dispatch("find", args("window", "right", "text", "Beta"));
        assertEquals("a second find keeps the ids of the first", id,
                again.getJSONArray("matches").getJSONObject(0).getInt("node_id"));
        assertEquals(RIGHT, again.getString("package"));
        assertEquals(LEFT, dispatch("find", args("text", "Alpha")).getString("package"));
    }

    @Test public void waitComparesThePackageWithTheNamedWindow() throws Exception {
        split();
        String[][] cases = {{"right", RIGHT, "true"}, {"right", LEFT, "false"}, {"right", "com.not.there", "false"},
                {"left", LEFT, "true"}, {LEFT, RIGHT, "false"}};
        for (String[] c : cases) {
            JSONObject res = dispatch("wait", args("window", c[0], "package", c[1], "timeout_ms", 0, "return_tree", false));
            assertEquals(c[0] + " " + c[1], c[2], String.valueOf(res.getBoolean("matched")));
        }
        assertTrue(dispatch("wait", args("package", LEFT, "timeout_ms", 0, "return_tree", false)).getBoolean("matched"));
    }

    @Test public void theFocusInTheOtherHalfIsNoAppChange() throws Exception {
        AccessibilityWindowInfo[] w = split();
        Node button = button(RIGHT, "Gamma", 170, 100);
        onClick(button, () -> touch(a.service.getWindows().get(1)));
        a.clear();
        w[0] = half(LEFT, leftHalf, button(LEFT, "Alpha", 20, 20));
        w[1] = half(RIGHT, rightHalf, button);
        divider();
        touch(w[0]);
        JSONObject res = dispatch("click", args("window", "right", "text", "Gamma"));
        assertEquals("sent", res.getString("outcome"));
        assertFalse(res.toString(), res.getBoolean("app_changed"));
        assertFalse(res.getBoolean("window_changed"));
        assertEquals(RIGHT, res.getJSONObject("screen").getString("package"));
        assertFalse(res.getJSONObject("screen").has("tree_package"));
        assertEquals(LEFT, dispatch("get_tree", args("window", "left")).getJSONObject("screen").getString("package"));
    }

    @Test public void everyAppStaysInTheWindowListBesideBarsAndKeyboard() throws Exception {
        String ui = "com.android.systemui";
        a.window(AccessibilityWindowInfo.TYPE_SYSTEM, "Taskbar", new Rect(0, 450, 320, 470), null);
        a.window(AccessibilityWindowInfo.TYPE_SYSTEM, "Status bar", new Rect(0, 0, 320, 10),
                Node.of(ui, "FrameLayout", 0, 0, 320, 10));
        a.window(AccessibilityWindowInfo.TYPE_INPUT_METHOD, "Keyboard", new Rect(0, 300, 320, 450), null);
        a.window(AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER, "Divider", new Rect(162, 233, 320, 237), null);
        divider();
        String[] pkgs = {"com.example.one", "com.example.two", "com.example.three"};
        Rect[] places = {leftHalf, new Rect(162, 0, 320, 233), new Rect(162, 237, 320, 470)};
        for (int i = 0; i < 3; i++) half(pkgs[i], places[i], button(pkgs[i], "Go", places[i].left + 5, places[i].top + 5));
        for (JSONArray list : new JSONArray[] {
                dispatch("status", new JSONObject()).getJSONArray("windows"),
                dispatch("get_tree", new JSONObject()).getJSONObject("screen").getJSONArray("windows"),
                dispatch("get_tree", args("window", 999)).getJSONArray("windows")}) {
            for (String pkg : pkgs) assertTrue(list.toString(), list.toString().contains(pkg));
        }
    }

    // ------------------------------------------------ nothing but the system is listed

    private static final String UI = "com.android.systemui";

    /** What Android lists while the system covers the apps: a bar, and what covers them, if at is not null. */
    private void covered(Rect at) {
        covered(at, null);
    }

    /** @param title of what covers them: the shade has none, a dialog of the system's always, if only a blank one */
    private void covered(Rect at, String title) {
        a.clear();
        a.window(AccessibilityWindowInfo.TYPE_SYSTEM, "Taskbar", new Rect(0, 450, 320, 470), Node.of(LEFT, "FrameLayout", 0, 450, 320, 470));
        if (at != null) touch(a.window(AccessibilityWindowInfo.TYPE_SYSTEM, title, at, root(UI, at, button(UI, "Clear all", 20, 20))));
    }

    /** Which of the ways an app's window is hidden applies, for reads and inputs, by any name of it. */
    @Test public void aWindowThatIsNotListedSaysWhatHidesIt() throws Exception {
        Rect screen = new Rect(0, 0, 320, 470);
        KeyguardManager lock = TestApp.app().getSystemService(KeyguardManager.class);
        for (Object name : new Object[] {LEFT + ".app", "left", 999}) {
            for (Object[] call : new Object[][] {{"get_tree", args()}, {"click", args("text", "Go")}, {"global_action", args("action", "back")},
                    {"wait", args("text", "Go", "timeout_ms", 0)}, {"same_window", args("others", new JSONArray())},
                    {"same_window", args("others", new JSONArray().put(998), "wait_ms", 0)}}) {
                JSONObject p = ((JSONObject) call[1]).put("window", name instanceof String && !"left".equals(name) ? args("package", name) : name);
                String what = call[0] + " " + p + ": ";
                covered(screen);
                JSONObject r = dispatch((String) call[0], new JSONObject(p.toString()));
                assertEquals(what + r, "window_not_found", r.optString("error_code"));
                assertTrue(what + r, r.optString("hint").contains("shade") && r.optString("hint").contains("dismiss_notifications"));
                assertTrue(what + r, r.optBoolean("shade_open"));

                for (boolean pin : new boolean[] {true, false}) {
                    shadowOf(lock).setKeyguardLocked(true);
                    shadowOf(lock).setIsDeviceLocked(pin);
                    r = dispatch((String) call[0], new JSONObject(p.toString()));
                    assertEquals(what + r, "window_not_found", r.optString("error_code"));
                    assertTrue(what + r, r.optString("hint").contains("lock screen") && r.optString("hint").contains(pin ? "Ask the user" : "wake"));
                    assertFalse(what + r, r.has("shade_open"));
                    shadowOf(lock).setKeyguardLocked(false);
                    shadowOf(lock).setIsDeviceLocked(false);
                }

                for (String title : new String[] {"Power menu", " "}) {
                    covered(screen, title);
                    r = dispatch((String) call[0], new JSONObject(p.toString()));
                    assertEquals(what + r, "window_not_found", r.optString("error_code"));
                    assertTrue(what + r, r.optString("hint").contains("back, without window") && !r.optString("hint").contains("shade"));
                    assertFalse(what + r, r.has("shade_open"));

                    // A shade with a title: Android offers to dismiss it.
                    shadowOf(a.service).setSystemActions(java.util.Collections.singletonList(new AccessibilityNodeInfo.AccessibilityAction(
                            android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE, "Dismiss")));
                    r = dispatch((String) call[0], new JSONObject(p.toString()));
                    shadowOf(a.service).setSystemActions(null);
                    assertTrue(what + r, r.optString("hint").contains("dismiss_notifications") && r.optBoolean("shade_open"));
                }

                // Nothing hides them, and yet none is listed. No other window ever gets the id of one that is gone.
                for (Rect panel : new Rect[] {null, new Rect(200, 100, 320, 200)}) {
                    covered(panel);
                    r = dispatch((String) call[0], new JSONObject(p.toString()));
                    assertEquals(what + r, "window_not_found", r.optString("error_code"));
                    String says = name instanceof Integer ? "" : p.has("timeout_ms") || p.has("wait_ms") ? "still lists no app window" : "phone_wait (wait() in a script)";
                    assertTrue(what + r, says.isEmpty() ? !r.has("hint") : r.optString("hint").contains(says));
                    assertFalse(what + r, r.has("shade_open"));
                }

                // With an app beside or under it the name is wrong, or its window gone.
                covered(new Rect(200, 100, 320, 200));
                half(RIGHT, rightHalf, button(RIGHT, "Other", 170, 20));
                r = dispatch((String) call[0], new JSONObject(p.toString()));
                assertEquals(what + r, "window_not_found", r.optString("error_code"));
                assertFalse(what + r, r.has("hint") || r.has("shade_open"));
            }
        }
    }

    /** That an app isn't responding is a question of Android itself. It hides every app until somebody answers. */
    @Test public void aQuestionThatHidesEveryAppIsNamed() throws Exception {
        Rect at = new Rect(20, 180, 300, 300);
        for (Object name : new Object[] {LEFT + ".app", "left", 999}) {
            for (String title : new String[] {"Slow isn't responding", " ", null}) {
                for (boolean app : new boolean[] {false, true}) {
                    a.clear();
                    a.window(AccessibilityWindowInfo.TYPE_SYSTEM, title, at, root("android", at, button("android", "Wait", 40, 200)));
                    a.window(AccessibilityWindowInfo.TYPE_SYSTEM, "Taskbar", new Rect(0, 450, 320, 470), Node.of(LEFT, "FrameLayout", 0, 450, 320, 470));
                    if (app) half(RIGHT, rightHalf, button(RIGHT, "Other", 170, 20));
                    JSONObject r = dispatch("click", args("text", "Go", "window", name));
                    assertEquals(r.toString(), "window_not_found", r.optString("error_code"));
                    boolean asks = !app && title != null && !title.trim().isEmpty();
                    assertEquals(r.toString(), asks, r.optString("hint").contains("Android asks something"));
                    if (asks) assertTrue(r.toString(), r.optString("hint").contains("phone_get_tree without window"));
                    assertFalse(r.toString(), r.has("shade_open"));
                }
            }
        }
        a.clear();
        touch(a.window(AccessibilityWindowInfo.TYPE_SYSTEM, "Slow isn't responding", at, root("android", at, button("android", "Wait", 40, 200))));
        assertTrue("where the hint leads", dispatch("get_tree", args()).toString().contains("Wait"));
    }

    /** A permission prompt or the shade over the app: no scrolling brings out what is under it. */
    @Test public void whatIsNotThereForSomethingOfAndroidsInFrontSaysSo() throws Exception {
        String shop = "com.example.shop", asks = "com.android.permissioncontroller";
        Rect screen = new Rect(0, 0, 320, 470), dialog = new Rect(40, 150, 280, 330);
        for (String front : new String[] {asks, UI, UI + " menu", UI + " small", "locked", shop, "settings"}) {
            for (Object window : new Object[] {null, "id"}) {
                a.clear();
                AccessibilityWindowInfo app = a.window(APP, "Shop", screen, root(shop, screen, button(shop, "Try again", 20, 20)));
                touch(app);
                JSONObject named = window == null ? args() : args("window", app.getId());
                String tree = dispatch("get_tree", new JSONObject(named.toString()).put("format", "json")).getJSONObject("screen").getJSONArray("nodes").toString();
                int id = 0;
                for (int i = 0; i < new JSONArray(tree).length(); i++) {
                    JSONObject n = new JSONArray(tree).getJSONObject(i);
                    if ("Try again".equals(n.optString("text"))) id = n.getInt("node_id");
                }
                assertTrue(tree, id > 0);

                boolean over = front.equals(asks), shade = front.equals(UI) || front.endsWith(" menu") || front.equals("locked");
                a.clear();
                String pkg = front.equals("settings") ? asks : front.startsWith(UI) || shade ? UI : front;
                Rect at = shade || front.equals("settings") ? screen : dialog;
                touch(a.window(pkg.equals(UI) ? AccessibilityWindowInfo.TYPE_SYSTEM : APP, front.equals(UI) ? null : "", at,
                        root(pkg, at, button(pkg, "While using the app", at.left + 10, at.top + 20))));
                KeyguardManager lock = TestApp.app().getSystemService(KeyguardManager.class);
                String says = over ? "Android asks something" : front.equals(UI) ? "dismiss_notifications" : front.endsWith(" menu") ? "Something of Android's" : "";
                for (JSONObject p : new JSONObject[] {args("node_id", id), args("text", "Try again")}) {
                    String what = front + (window == null ? " " : " by window ") + p + ": ";
                    boolean node = p.has("node_id");
                    if (front.equals("locked")) {
                        // Before an input that is said by device_locked: only the search is asked here.
                        if (node) continue;
                        shadowOf(lock).setKeyguardLocked(true);
                        JSONObject r = dispatch("wait", p.put("timeout_ms", 0));
                        shadowOf(lock).setKeyguardLocked(false);
                        assertTrue(what + r, r.optString("hint").contains("lock screen"));
                        continue;
                    }
                    JSONObject r = dispatch("click", p);
                    assertEquals(what + r, node ? "stale_node" : "no_match", r.optString("error_code"));
                    assertEquals(what + r, "not_sent", r.optString("outcome"));
                    assertEquals(what + r, !says.isEmpty(), r.has("hint"));
                    assertTrue(what + r, r.optString("hint").contains(says));
                }
                if (over) {
                    JSONObject r = dispatch("click", args("desc", "While using the app"));
                    assertTrue("the more exact one first: " + r, r.optString("hint").contains("text"));
                    assertFalse(r.toString(), r.optString("hint").contains("Android asks"));
                    r = dispatch("click", args("text", "Try again", "window", a.service.getWindows().get(0).getId()));
                    assertEquals("a window that is named is meant: " + r, "no_match", r.optString("error_code"));
                    assertFalse(r.toString(), r.has("hint"));
                }
            }
        }
    }

    /** A prompt in the other half says nothing about a node in this one. */
    @Test public void aQuestionInTheOtherHalfIsNotInTheWay() throws Exception {
        String asks = "com.android.permissioncontroller";
        Node go = button(LEFT, "Go", 20, 20);
        AccessibilityWindowInfo own = half(LEFT, leftHalf, go);
        divider();
        AccessibilityWindowInfo prompt = half(asks, rightHalf, button(asks, "Allow", 170, 20));
        touch(prompt);
        JSONArray nodes = dispatch("get_tree", args("window", own.getId(), "format", "json")).getJSONObject("screen").getJSONArray("nodes");
        int id = 0;
        for (int i = 0; i < nodes.length(); i++) if ("Go".equals(nodes.getJSONObject(i).optString("text"))) id = nodes.getJSONObject(i).getInt("node_id");
        Object tree = ReflectionHelpers.<Map<?, ?>>getField(a.service, "scopedCurrent").get(own.getId());
        AccessibilityNodeInfo held = ReflectionHelpers.getField(ReflectionHelpers.<List<?>>getField(tree, "entries").get(id % 1000 - 1), "node");
        shadowOf(held).setRefreshReturnValue(false);
        JSONObject r = dispatch("click", args("node_id", id));
        assertEquals(r.toString(), "stale_node", r.optString("error_code"));
        assertFalse(r.toString(), r.has("hint"));
    }

    /** The handle under the cursor is a window like a drop-down, but there is nothing in it and it is gone at once. */
    @Test public void theHandleOfATextFieldIsNoWindowToLookInto() throws Exception {
        Object[][] small = {{"Popup Window", 40, 40, false}, {"Popup Window", 20, 24, false}, {"Popup Window", 47, 47, false},
                {"Popup Window", 48, 40, true}, {"Popup Window", 40, 48, true}, {"Popup Window", 200, 40, true}, {"Tip", 40, 40, true}, {null, 40, 40, true}};
        for (Object[] s : small) {
            a.clear();
            AccessibilityWindowInfo w = a.window(APP, (String) s[0], new Rect(100, 100, 100 + (int) s[1], 100 + (int) s[2]),
                    Node.of(LEFT, "FrameLayout", 100, 100, 100 + (int) s[1], 100 + (int) s[2]));
            a.app("Left", root(LEFT, new Rect(0, 0, 320, 470), button(LEFT, "Go", 5, 5)));
            for (JSONArray list : new JSONArray[] {
                    dispatch("status", new JSONObject()).getJSONArray("windows"),
                    dispatch("get_tree", new JSONObject()).getJSONObject("screen").getJSONArray("windows"),
                    dispatch("get_tree", args("window", 999)).getJSONArray("windows")}) {
                assertEquals(s[0] + " " + s[1] + "x" + s[2] + " " + list, (boolean) s[3] ? 2 : 1, list.length());
            }
            JSONObject named = dispatch("get_tree", args("window", w.getId()));
            assertEquals(named.toString(), w.getId(), named.getJSONObject("screen").getJSONObject("window").getInt("id"));
            shadowOf(w).setActive(true);
            assertEquals("in use", 2, dispatch("status", new JSONObject()).getJSONArray("windows").length());
        }
    }

    // ------------------------------------------------ odds and ends

    /** Text that takes time to read, as a large screen does. */
    private static final class SlowText implements CharSequence {
        private final String s;

        SlowText(String s) {
            this.s = s;
        }

        @Override public int length() {
            return s.length();
        }

        @Override public char charAt(int i) {
            return s.charAt(i);
        }

        @Override public CharSequence subSequence(int from, int to) {
            return this;
        }

        @Override public String toString() {
            ShadowSystemClock.advanceBy(Duration.ofMillis(30));
            return s;
        }
    }

    @Test public void aShortWaitForSomethingAbsentFinishesItsScan() throws Exception {
        Node label = Node.of(LEFT, "TextView", 20, 20, 200, 60).id("com.example.left:id/title");
        label.info.setText(new SlowText("Hello"));
        a.app("Left", root(LEFT, new Rect(0, 0, 320, 470), label));
        for (int ms : new int[] {0, 1, 5, 20, 100}) {
            JSONObject absent = dispatch("wait", args("res_id", "no_such_id", "gone", true, "timeout_ms", ms, "return_tree", false));
            assertTrue("absent, " + ms + " ms", absent.getBoolean("matched"));
            JSONObject there = dispatch("wait", args("res_id", "title", "gone", true, "timeout_ms", ms, "return_tree", false));
            assertFalse("on screen, " + ms + " ms", there.getBoolean("matched"));
        }
    }

    @Test public void theActionLogSaysWhichPixelsWereMeant() throws Exception {
        split();
        dispatch("click", args("window", "right", "x", 900, "y", 5, "return_tree", false));
        dispatch("click", args("window", "right", "x", 900, "y", 5, "coord_space", "window", "return_tree", false));
        dispatch("drag", args("window", "right", "x1", 900, "y1", 5, "x2", 901, "y2", 5, "return_tree", false));
        dispatch("scroll", args("window", "right", "x1", 900, "y1", 5, "x2", 901, "y2", 5, "coord_space", "window", "return_tree", false));
        dispatch("click", args("x", 900, "y", 5, "return_tree", false));
        JSONArray log = dispatch("status", new JSONObject()).getJSONArray("last_actions");
        String[] want = {"click (900,5) screen px", "click (900,5) window px", "drag (900,5)->(901,5) screen px",
                "swipe (900,5)->(901,5) window px", "click (900,5) screen px"};
        for (int i = 0; i < want.length; i++) assertEquals(want[i], log.getJSONObject(i).getString("summary"));
    }

    /** After an unknown outcome the log is asked how far a form was filled: it names the field, never what was typed. */
    @Test public void theActionLogNamesTheFieldThatWasTypedInto() throws Exception {
        String[][] cases = {
            {"{\"res_id\":\"postcode\"}", "set 6 chars res_id=postcode"},
            {"{\"hint\":\"Postcode\"}", "set 6 chars hint=\"Postcode\""},
            {"{\"desc\":\"" + "Post ".repeat(40) + "\",\"class\":\"EditText\"}", null},
            {"{\"editable\":true,\"index\":2,\"within\":{\"res_id\":\"address\"}}", "set 6 chars editable=true within index=2"},
            // The text of a field is what somebody typed into it.
            {"{\"text\":\"411 37\"}", "set 6 chars target"},
            {"{\"text\":\"411 37\",\"res_id\":\"postcode\"}", "set 6 chars res_id=postcode"},
            {"{\"text_regex\":\"411 .*\"}", "set 6 chars text_regex"},
            {"\"411 37\"", "set 6 chars target"},
        };
        a.app("Left", root(LEFT, new Rect(0, 0, 320, 470), button(LEFT, "Pay", 20, 20)));
        for (String[] c : cases) {
            dispatch("type", new JSONObject("{\"text\":\"411 38\",\"return_tree\":false,\"target\":" + c[0] + "}"));
            JSONArray log = dispatch("status", new JSONObject()).getJSONArray("last_actions");
            String summary = log.getJSONObject(log.length() - 1).getString("summary");
            if (c[1] != null) assertEquals(c[1], summary);
            else assertTrue(summary, summary.startsWith("set 6 chars desc=\"Post Post") && summary.length() < 80);
            assertFalse(log.toString(), log.toString().contains("411"));
        }
    }

    @Test public void theActivityListKnowsTheWindowTools() throws Exception {
        String unknown = TestApp.app().getString(R.string.activity_tool_unknown);
        for (String tool : new String[] {"phone_get_pixels", "phone_ocr", "phone_lock"}) {
            JSONObject answer = args("entries", new JSONArray().put(args("kind", "call", "tool", tool, "result", "ok")));
            String title = ActivityLog.title(TestApp.app(), ActivityLog.parse(answer).get(0));
            assertNotEquals(tool, unknown, title);
        }
    }
}
