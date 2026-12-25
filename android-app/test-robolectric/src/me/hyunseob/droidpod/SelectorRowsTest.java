package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.fail;
import static org.robolectric.Shadows.shadowOf;

import android.graphics.Rect;
import android.os.PowerManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.function.ThrowingRunnable;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.util.ReflectionHelpers;

/**
 * Selectors on real-world layouts found while driving a phone: list rows
 * whose label is a sibling of their button, nested class names, Unicode
 * spaces in times, find keeping earlier node_ids, wait on a selector, and
 * read_list finding the rows of a list wrapped in app bars or tall wrappers.
 */
@RunWith(RobolectricTestRunner.class)
public class SelectorRowsTest {
    private static final String CLOCK = "com.android.deskclock";
    private static final String SETTINGS = "com.android.settings";
    private static final String WEB = "com.android.chrome";

    @Before
    public void freshInstall() {
        TestApp.reset();
        A11y.reset();
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(5));
    }

    private static Node view(String pkg, String cls, int l, int t, int r, int b) {
        return Node.of(pkg, cls.contains(".") ? cls : "android.widget." + cls, l, t, r, b);
    }

    /** Clock's alarm list: each row is a plain ViewGroup holding the time and an Expand button. */
    private static Node alarms() {
        String p = CLOCK;
        Node list = view(p, "androidx.recyclerview.widget.RecyclerView", 0, 60, 320, 470).scroll().id(p + ":id/alarm_recycler_view");
        list.add(
                view(p, "android.view.ViewGroup", 0, 60, 320, 160).add(
                        view(p, "TextView", 16, 70, 200, 120).text("\uc624\uc804\u200a7:45").id(p + ":id/digital_clock"),
                        view(p, "ImageButton", 260, 80, 310, 130).desc("Expand").click().id(p + ":id/arrow"),
                        view(p, "Switch", 200, 80, 250, 130).click().check(true).id(p + ":id/onoff")),
                view(p, "android.view.ViewGroup", 0, 160, 320, 260).add(
                        view(p, "TextView", 16, 170, 200, 220).text("\uc624\uc804\u200a8:30").id(p + ":id/digital_clock"),
                        view(p, "ImageButton", 260, 180, 310, 230).desc("Expand").click().id(p + ":id/arrow"),
                        view(p, "Switch", 200, 180, 250, 230).click().check(false).id(p + ":id/onoff")));
        Node picker = view(p, "android.widget.RadialTimePickerView$RadialPickerTouchHelper", 0, 270, 320, 300).desc("Hour picker");
        return view(p, "FrameLayout", 0, 0, 320, 470).add(
                view(p, "TextView", 16, 10, 200, 50).text("Alarm").id(p + ":id/title"), list, picker);
    }

    private static JSONObject find(A11y a, String params) throws Exception {
        return a.service.find(new JSONObject(params));
    }

    /** The tabs button of a browser: read() shows the number in it, and find did not. */
    @Test public void aButtonWithItsWordsInItHasALabel() throws Exception {
        A11y a = new A11y();
        a.app("Page", view(WEB, "FrameLayout", 0, 0, 320, 470).add(
                view(WEB, "FrameLayout", 0, 0, 60, 60).click().desc("Tabs").id(WEB + ":id/tabs").add(view(WEB, "TextView", 10, 10, 50, 50).text("45")),
                view(WEB, "Button", 60, 0, 120, 60).click().text("Menu").id(WEB + ":id/menu").add(view(WEB, "TextView", 70, 10, 110, 50).text("new")),
                view(WEB, "FrameLayout", 120, 0, 180, 60).desc("Plain").id(WEB + ":id/plain").add(view(WEB, "TextView", 130, 10, 170, 50).text("7"))));
        JSONObject tabs = find(a, "{\"desc\":\"Tabs\"}").getJSONArray("matches").getJSONObject(0);
        assertEquals(tabs.toString(), "45", tabs.optString("label"));
        assertEquals("its own text stays what it is", "", tabs.getString("text"));
        for (String id : new String[] {"menu", "plain"}) {
            JSONObject other = find(a, "{\"res_id\":\"" + id + "\"}").getJSONArray("matches").getJSONObject(0);
            assertFalse(other.toString(), other.has("label"));
        }
    }

    /** The root of a web app listens to all clicks. Its few words are no label of it: an agent has to see where they are. */
    @Test public void aWebAppIsNoRow() throws Exception {
        A11y a = new A11y();
        Node app = view(WEB, "View", 0, 60, 320, 300).click().id("root").add(
                view(WEB, "TextView", 0, 60, 320, 90).text("todos"),
                view(WEB, "EditText", 0, 100, 320, 130).edit().hint("What needs to be done?"),
                view(WEB, "CheckBox", 0, 140, 40, 170).click().check(false), view(WEB, "TextView", 50, 140, 300, 170).text("alpha"),
                view(WEB, "CheckBox", 0, 180, 40, 210).click().check(true), view(WEB, "TextView", 50, 180, 300, 210).text("beta"));
        // A field with its name, and a button that empties it, are one thing.
        Node search = view(WEB, "View", 0, 310, 320, 350).click().id("search").add(
                view(WEB, "TextView", 0, 310, 60, 350).text("Name"),
                view(WEB, "EditText", 60, 310, 280, 350).edit().text("Kim"),
                view(WEB, "Button", 280, 310, 320, 350).click().desc("Clear"));
        a.app("Page", view(WEB, "FrameLayout", 0, 0, 320, 470).add(app, search));
        String tree = a.service.getTree(new JSONObject()).getJSONObject("screen").getString("tree");
        assertTrue(tree, tree.contains("TextView \"alpha\" [50,140,300,170]") && tree.contains("TextView \"beta\" [50,180,300,210]"));
        assertFalse(tree, tree.contains("todos |"));
        assertTrue(tree, tree.contains("View \"Name\" #search click"));
    }

    /** A timer rings in a little window of the clock over the browser: a wait for the clock says where it is. */
    @Test public void aWaitForAnAppSaysWhenItsWindowIsNotInFront() throws Exception {
        for (boolean rings : new boolean[] {true, false}) {
            A11y a = new A11y();
            a.app("Page", view(WEB, "FrameLayout", 0, 0, 320, 470));
            if (rings) {
                a.clear().window(AccessibilityWindowInfo.TYPE_SYSTEM, "", new Rect(40, 0, 280, 90), view(CLOCK, "FrameLayout", 40, 0, 280, 90).add(
                        view(CLOCK, "Button", 50, 50, 150, 80).click().text("Dismiss")));
                a.app("Page", view(WEB, "FrameLayout", 0, 0, 320, 470));
            }
            JSONObject r = a.service.waitFor(new JSONObject().put("package", CLOCK).put("timeout_ms", 0).put("return_tree", false),
                    android.os.SystemClock.uptimeMillis() + 5000);
            assertFalse(r.toString(), r.getBoolean("matched"));
            assertEquals(r.toString(), rings, r.optString("hint").contains("as window instead of package"));
            if (!rings) continue;
            r = a.service.waitFor(new JSONObject().put("window", CLOCK).put("text", "Dismiss").put("timeout_ms", 0).put("return_tree", false),
                    android.os.SystemClock.uptimeMillis() + 5000);
            assertTrue(r.toString(), r.getBoolean("matched"));
        }
    }

    /** resolveSelector, as click uses it; returns the target's class and top, or the error code. */
    private static String resolve(A11y a, String params) throws Exception {
        return resolve(a, params, false);
    }

    private static String resolve(A11y a, String params, boolean longClick) throws Exception {
        try {
            return target(a, params, longClick);
        } catch (BridgeException e) {
            return e.code;
        }
    }

    /** What the answer to a click that found nothing advises; null when that is only the usual. */
    private static String advice(A11y a, String params) throws Exception {
        try {
            throw new AssertionError(params + " finds " + target(a, params, false));
        } catch (BridgeException e) {
            assertEquals(params, "no_match", e.code);
            assertTrue(params, e.attachScreen);
            return e.extra.optString("hint", null);
        }
    }

    private static String target(A11y a, String params, boolean longClick) throws Exception {
        JSONObject p = new JSONObject(params);
        Selector sel = PhoneAccessibilityService.selectorFrom(p);
        Method m = PhoneAccessibilityService.class.getDeclaredMethod(
                "resolveSelector", Selector.class, boolean.class, boolean.class, JSONObject.class);
        m.setAccessible(true);
        try {
            AccessibilityNodeInfo n = (AccessibilityNodeInfo) m.invoke(a.service, sel, longClick, false, p);
            android.graphics.Rect r = new android.graphics.Rect();
            n.getBoundsInScreen(r);
            return n.getClassName() + "@" + r.top;
        } catch (InvocationTargetException e) {
            throw (Exception) e.getCause();
        }
    }

    /** What resolveNode makes of a node_id: "ok" or the error code. */
    private static String resolveId(A11y a, int nodeId) throws Exception {
        Method m = PhoneAccessibilityService.class.getDeclaredMethod("resolveNode", int.class);
        m.setAccessible(true);
        try {
            m.invoke(a.service, nodeId);
            return "ok";
        } catch (InvocationTargetException e) {
            if (!(e.getCause() instanceof BridgeException)) throw e;
            return ((BridgeException) e.getCause()).code;
        }
    }

    @Test
    public void withinFindsTheRowAroundASiblingLabel() throws Exception {
        A11y a = new A11y();
        a.app("Clock", alarms());
        assertEquals("the button beside 7:45, not the one beside 8:30",
                "android.widget.ImageButton@80", resolve(a, "{\"desc\":\"Expand\",\"within\":\"\uc624\uc804 7:45\"}"));
        assertEquals("android.widget.ImageButton@180",
                resolve(a, "{\"desc\":\"Expand\",\"within\":{\"text\":\"8:30\"}}"));
        assertEquals("android.widget.Switch@180",
                resolve(a, "{\"class\":\"Switch\",\"within\":{\"text_regex\":\"8:30$\"}}"));
        assertEquals("a row label that matches nothing", "no_match",
                resolve(a, "{\"desc\":\"Expand\",\"within\":\"9:00\"}"));
        assertEquals("a label in both rows is never guessed between", "ambiguous_selector",
                resolve(a, "{\"desc\":\"Expand\",\"within\":\"\uc624\uc804\"}"));
        JSONObject r = find(a, "{\"desc\":\"Expand\",\"within\":\"7:45\"}");
        assertEquals(1, r.getInt("count"));
        // A container that holds the target itself still works as before.
        assertEquals("android.widget.ImageButton@80",
                resolve(a, "{\"desc\":\"Expand\",\"within\":\"#alarm_recycler_view\",\"index\":0}"));
        assertEquals("a second # is part of the id", "no_match",
                resolve(a, "{\"desc\":\"Expand\",\"within\":\"##alarm_recycler_view\",\"index\":0}"));
    }

    @Test
    public void nestedClassesAndUnicodeSpacesMatch() throws Exception {
        A11y a = new A11y();
        a.app("Clock", alarms());
        assertEquals(1, find(a, "{\"class\":\"RadialTimePickerView$RadialPickerTouchHelper\"}").getInt("count"));
        assertEquals(1, find(a, "{\"class\":\"RadialPickerTouchHelper\"}").getInt("count"));
        assertEquals(1, find(a, "{\"class\":\"android.widget.RadialTimePickerView$RadialPickerTouchHelper\"}").getInt("count"));
        assertEquals(1, find(a, "{\"text\":\"\uc624\uc804 7:45\"}").getInt("count"));
        // The match reports the class the way the tree and read() do.
        JSONObject m = find(a, "{\"text\":\"\uc624\uc804 8:30\"}").getJSONArray("matches").getJSONObject(0);
        assertEquals("TextView", m.getString("class"));
        JSONObject screen = a.service.captureScreen(new JSONObject("{\"format\":\"json\"}"));
        JSONObject first = screen.getJSONArray("nodes").getJSONObject(0);
        assertTrue("read() nodes carry node_id: " + first, first.has("node_id"));
        assertFalse(first.has("id"));
        assertTrue("read() nodes carry class: " + first, first.has("class"));
        assertFalse(first.has("cls"));
    }

    @Test
    public void findKeepsTheIdsOfAnUnchangedScreen() throws Exception {
        A11y a = new A11y();
        a.app("Clock", alarms());
        JSONObject tree = a.service.captureScreen(new JSONObject("{\"format\":\"json\"}"));
        int fromTree = tree.getJSONArray("nodes").getJSONObject(0).getInt("node_id");
        int first = find(a, "{\"desc\":\"Expand\",\"index\":0}").getJSONArray("matches").getJSONObject(0).getInt("node_id");
        int second = find(a, "{\"text\":\"8:30\"}").getJSONArray("matches").getJSONObject(0).getInt("node_id");
        assertEquals("an id from the tree survives a find", "ok", resolveId(a, fromTree));
        assertEquals("an id from the first find survives a second", "ok", resolveId(a, first));
        assertEquals("ok", resolveId(a, second));
        assertEquals("the same node keeps its id", first,
                find(a, "{\"desc\":\"Expand\",\"index\":0}").getJSONArray("matches").getJSONObject(0).getInt("node_id"));

        // After an input the next find starts a fresh tree: the old ids go stale.
        a.service.noteInput();
        InputPauseGuard.beforeInput(a.service);
        int fresh = find(a, "{\"desc\":\"Expand\",\"index\":0}").getJSONArray("matches").getJSONObject(0).getInt("node_id");
        assertTrue(fresh != first);
        assertEquals("stale_node", resolveId(a, first));
        assertEquals("ok", resolveId(a, fresh));

        // Another window in front: a fresh tree as well.
        a.clear().app("Clock", alarms());
        int other = find(a, "{\"desc\":\"Expand\",\"index\":0}").getJSONArray("matches").getJSONObject(0).getInt("node_id");
        assertTrue(other / 1000 != fresh / 1000);
        assertEquals("stale_node", resolveId(a, fresh));
    }

    private static int idFromTree(A11y a, String params) throws Exception {
        JSONArray nodes = a.service.captureScreen(new JSONObject(params).put("format", "json")).getJSONArray("nodes");
        return nodes.getJSONObject(1).getInt("node_id");
    }

    /** A client that reads the screen again goes on with an id it has from before. */
    @Test
    public void readingAgainKeepsTheIdsUntilAnInput() throws Exception {
        A11y a = new A11y();
        AccessibilityWindowInfo clock = a.app("Clock", alarms());
        for (String params : new String[] {"{}", "{\"window\":" + clock.getId() + "}"}) {
            int first = idFromTree(a, params);
            // A call that is about to act has not acted yet: its own node_id is looked up only then.
            a.service.noteInput();
            a.service.noteInput(clock.getId());
            int second = idFromTree(a, params);
            assertTrue(second != first);
            assertEquals(params, "ok", resolveId(a, first));
            assertEquals("ok", resolveId(a, second));
            idFromTree(a, params);
            int fourth = idFromTree(a, params);
            assertEquals("the first of four trees", "ok", resolveId(a, first));
            int fifth = idFromTree(a, params);
            assertEquals("not kept for ever", "stale_node", resolveId(a, first));
            assertEquals("ok", resolveId(a, second));

            InputPauseGuard.beforeInput(a.service); // of any client
            assertEquals("stale_node", resolveId(a, fourth));
            assertEquals("the latest tree is checked node by node", "ok", resolveId(a, fifth));
            int after = idFromTree(a, params);
            assertEquals("stale_node", resolveId(a, fifth));
            assertEquals("ok", resolveId(a, after));
        }
    }

    @Test
    public void noIdIsKeptAcrossAProtectedAppOrAnotherWindow() throws Exception {
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, "com.x8bit.bitwarden")
                .putBoolean(Prefs.KEY_SENSITIVE_GUARD, true).commit();
        A11y a = new A11y();
        AccessibilityWindowInfo clock = a.app("Clock", alarms());
        int before = idFromTree(a, "{}");
        a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Vault", new Rect(0, 0, 320, 470),
                view("com.x8bit.bitwarden", "FrameLayout", 0, 0, 320, 470));
        assertEquals("blocked_app", a.service.captureScreen(new JSONObject()).getString("error"));
        shadowOf(a.service).setWindows(java.util.Collections.singletonList(clock));
        idFromTree(a, "{}");
        assertEquals("stale_node", resolveId(a, before));

        before = idFromTree(a, "{}");
        shadowOf(clock).setTitle("Stopwatch");
        idFromTree(a, "{}");
        assertEquals("another screen of the app", "stale_node", resolveId(a, before));
    }

    /** Settings: a tree folds the title and the summary of a row into one label. */
    private static Node settings() {
        String p = SETTINGS;
        Node list = view(p, "androidx.recyclerview.widget.RecyclerView", 0, 60, 320, 400).id(p + ":id/recycler_view");
        String[][] rows = {{"Network & internet", "Mobile, Wi\u2011Fi, hotspot"}, {"Connected devices", "Bluetooth, pairing"},
                {"Battery", "80%"}};
        for (int i = 0; i < rows.length; i++) {
            int top = 60 + i * 60;
            list.add(view(p, "LinearLayout", 0, top, 320, top + 60).click().add(
                    view(p, "TextView", 16, top + 5, 200, top + 30).text(rows[i][0]).id("android:id/title"),
                    view(p, "TextView", 16, top + 30, 200, top + 55).text(rows[i][1]).id("android:id/summary"),
                    view(p, "Switch", 250, top + 5, 310, top + 55).click().check(false)));
        }
        return view(p, "FrameLayout", 0, 0, 320, 470).add(view(p, "TextView", 0, 0, 320, 40).text("Settings"), list);
    }

    @Test
    public void theLabelOfAFoldedRowFindsTheRow() throws Exception {
        A11y a = new A11y();
        a.app("Settings", settings());
        String row = "Network & internet | Mobile, Wi\u2011Fi, hotspot";
        assertTrue(a.service.captureScreen(new JSONObject()).getString("tree").contains("LinearLayout \"" + row + "\""));
        for (String text : new String[] {row, "network & internet | mobile, wi-fi, hotspot", "internet | Mobile"}) {
            assertEquals(text, "android.widget.LinearLayout@60", resolve(a, "{\"text\":\"" + text + "\"}"));
            assertTrue(text, waitNow(a, "{\"text\":\"" + text + "\"}").getBoolean("matched"));
            assertTrue(text, waitNow(a, "{\"text\":\"" + text + "\",\"clickable\":true}").getBoolean("matched"));
            for (String gone : GONE) {
                assertFalse(gone, waitNow(a, gone.replace("Uploading", text).replace("TextView", "LinearLayout")).getBoolean("matched"));
            }
            JSONObject scrolled = a.service.scroll(new JSONObject().put("until_text", text), android.os.SystemClock.uptimeMillis() + 20_000);
            assertTrue(scrolled.toString(), scrolled.getBoolean("found"));
            assertEquals(0, scrolled.getInt("scrolls"));
        }
        assertEquals("the switch of that row", "android.widget.Switch@65",
                resolve(a, "{\"class\":\"Switch\",\"within\":\"" + row + "\"}"));
        assertEquals("the other keys count for the row", "android.widget.LinearLayout@60",
                resolve(a, "{\"text\":\"" + row + "\",\"class\":\"LinearLayout\",\"clickable\":true,\"within\":\"#recycler_view\"}"));
        assertEquals("no_match", resolve(a, "{\"text\":\"" + row + "\",\"class\":\"TextView\"}"));
        assertEquals("labels of two rows", "no_match", resolve(a, "{\"text\":\"Network & internet | Bluetooth, pairing\"}"));
        assertFalse("exact", waitNow(a, "{\"text\":\"internet | Mobile\",\"exact\":true}").getBoolean("matched"));

        JSONObject found = find(a, "{\"text\":\"" + row + "\"}");
        assertEquals(1, found.getInt("count"));
        JSONObject m = found.getJSONArray("matches").getJSONObject(0);
        assertEquals("LinearLayout", m.getString("class"));
        assertEquals("find gives what the node itself says", "", m.getString("text"));
        assertEquals("ok", resolveId(a, m.getInt("node_id")));
        assertEquals(row, waitNow(a, "{\"text\":\"" + row + "\"}").getJSONObject("match").getString("text"));
    }

    /** The name of one note begins like that of another: the separator behind it tells them apart. */
    @Test
    public void aFoldedLabelCutAtItsSeparatorFindsTheRow() throws Exception {
        A11y a = new A11y();
        Node list = view(WEB, "ListView", 0, 60, 320, 400);
        String[][] rows = {{"Jeju packing list 2", "Tent, pegs", "13 Dec"}, {"Jeju packing list", "Flight Friday", "18 Dec"},
                {"School", "Class 4b", "18 Dec"}};
        for (int i = 0; i < rows.length; i++) {
            Node row = view(WEB, "LinearLayout", 0, 60 + i * 60, 320, 120 + i * 60).click();
            for (int k = 0; k < 3; k++) row.add(view(WEB, "TextView", 0, 60 + i * 60 + k * 20, 320, 80 + i * 60 + k * 20).text(rows[i][k]));
            list.add(row);
        }
        a.app("Memo", view(WEB, "FrameLayout", 0, 0, 320, 470).add(list));

        String[][] texts = {{"Jeju packing list 2 |", "60"}, {"jeju packing list 2 | ", "60"}, {"Jeju packing list |", "120"},
                {"| 13 Dec", "60"}, {" | Class 4b |", "180"}};
        for (String[] t : texts) {
            String want = "android.widget.LinearLayout@" + t[1], text = new JSONObject().put("text", t[0]).toString();
            assertEquals(t[0], want, resolve(a, text));
            assertEquals(t[0], 1, find(a, text).getInt("count"));
            assertTrue(t[0], waitNow(a, text).getBoolean("matched"));
            assertFalse(t[0], waitNow(a, new JSONObject().put("text_gone", t[0]).toString()).getBoolean("matched"));
            assertFalse("exact", waitNow(a, new JSONObject().put("text", t[0]).put("exact", true).toString()).getBoolean("matched"));
            JSONObject scrolled = a.service.scroll(new JSONObject().put("until_text", t[0]), android.os.SystemClock.uptimeMillis() + 20_000);
            assertTrue(scrolled.toString(), scrolled.getBoolean("found"));
            assertEquals(0, scrolled.getInt("scrolls"));
        }
        assertEquals("two rows", "ambiguous_selector", resolve(a, "{\"text\":\"| 18 Dec\"}"));
        assertEquals("in no row", "no_match", resolve(a, "{\"text\":\"packing |\"}"));

        String[][] patterns = {{"^School \\|", "180"}, {"^Jeju packing list \\|", "120"}, {"^Jeju packing list [|] F", "120"}, {"\\| 13 Dec$", "60"}};
        for (String[] t : patterns) {
            String re = new JSONObject().put("text_regex", t[0]).toString();
            assertEquals(t[0], "android.widget.LinearLayout@" + t[1], resolve(a, re));
            assertEquals(t[0], 1, find(a, re).getInt("count"));
            assertTrue(t[0], waitNow(a, re).getBoolean("matched"));
        }
        assertEquals("a | b is no separator", "no_match", resolve(a, "{\"text_regex\":\"^Tent.*Dec$|Nothing\"}"));
    }

    @Test
    public void aFoldedLabelThatWasCutFindsTheRow() throws Exception {
        A11y a = new A11y();
        a.app("Mail", view(WEB, "FrameLayout", 0, 0, 320, 470).add(view(WEB, "LinearLayout", 0, 60, 320, 120).click().add(
                view(WEB, "TextView", 16, 65, 300, 90).text("Mina Park"),
                view(WEB, "TextView", 16, 90, 300, 115).text("About the trip: ".repeat(40)))));
        String line = a.service.captureScreen(new JSONObject()).getString("tree");
        String shown = line.substring(line.indexOf('"') + 1, line.indexOf("…") + 1);
        assertTrue(shown, shown.startsWith("Mina Park | About") && shown.length() == 201);
        assertEquals("android.widget.LinearLayout@60", resolve(a, new JSONObject().put("text", shown).toString()));
        assertEquals(1, find(a, new JSONObject().put("text", shown).toString()).getInt("count"));
    }

    /** A title such as "Inbox | Mail" is an ordinary text, and is what was meant when it is there. */
    @Test
    public void aTextWithABarOfItsOwnComesFirst() throws Exception {
        A11y a = new A11y();
        a.app("Mail", view(WEB, "FrameLayout", 0, 0, 320, 470).add(
                view(WEB, "LinearLayout", 0, 0, 320, 60).click().add(
                        view(WEB, "TextView", 0, 0, 320, 30).text("Inbox"), view(WEB, "TextView", 0, 30, 320, 60).text("Mail")),
                view(WEB, "Button", 0, 60, 320, 120).text("Inbox | Mail - Chrome").click()));
        assertEquals("android.widget.Button@60", resolve(a, "{\"text\":\"Inbox | Mail\"}"));
        assertEquals("Inbox | Mail - Chrome", waitNow(a, "{\"text\":\"Inbox | Mail\"}").getJSONObject("match").getString("text"));
    }

    @Test
    public void withinCanNameTheControlItself() throws Exception {
        A11y a = new A11y();
        String p = WEB;
        a.app("Login", view(p, "FrameLayout", 0, 0, 320, 470).add(
                view(p, "Button", 0, 0, 320, 40).text("Sign in").id("signin").click(),
                view(p, "Button", 0, 40, 320, 80).text("Help").id("other").click(),
                view(p, "Button", 0, 80, 320, 120).text("Help").id("other").click()));
        assertEquals("android.widget.Button@0", resolve(a, "{\"text\":\"Sign in\",\"clickable\":true,\"within\":\"#signin\"}"));
        assertEquals("a key it does not have", "no_match", resolve(a, "{\"text\":\"Sign in\",\"class\":\"CheckBox\",\"within\":\"#signin\"}"));
        assertEquals("not between two", "no_match", resolve(a, "{\"text\":\"Help\",\"within\":\"#other\"}"));
        // The label of a row says "Expand" as well: the button beside it is still the one inside the row.
        a.clear().app("Clock", view(CLOCK, "FrameLayout", 0, 0, 320, 470).add(
                view(CLOCK, "androidx.recyclerview.widget.RecyclerView", 0, 60, 320, 260).scroll().add(
                        view(CLOCK, "android.view.ViewGroup", 0, 60, 320, 160).add(
                                view(CLOCK, "TextView", 16, 70, 200, 120).text("Expand"),
                                view(CLOCK, "ImageButton", 260, 80, 310, 130).desc("Expand").click()))));
        assertEquals("android.widget.ImageButton@80", resolve(a, "{\"text\":\"Expand\",\"within\":{\"class\":\"TextView\"}}"));
    }

    /** What the tree leaves out as too small is no rival to what it shows. */
    @Test
    public void aSliverUnderABarIsNoRival() throws Exception {
        A11y a = new A11y();
        a.app("Mail", view(WEB, "FrameLayout", 0, 0, 320, 470).add(
                view(WEB, "Button", 0, 100, 160, 140).text("Reply").click(),
                view(WEB, "Button", 0, 460, 160, 464).text("Reply").click()));
        assertEquals("android.widget.Button@100", resolve(a, "{\"text\":\"Reply\"}"));
        assertEquals("no_match", resolve(a, "{\"text\":\"Reply\",\"index\":1}"));
        a.clear().app("Mail", view(WEB, "FrameLayout", 0, 0, 320, 470).add(
                view(WEB, "Button", 0, 460, 160, 464).text("Reply").click()));
        assertEquals("the only one is still found", "android.widget.Button@460", resolve(a, "{\"text\":\"Reply\"}"));
    }

    @Test
    public void aFailedClickSaysWhichKeyIsWrong() throws Exception {
        A11y a = new A11y();
        a.app("Display", view(SETTINGS, "FrameLayout", 0, 0, 320, 470).add(
                view(SETTINGS, "LinearLayout", 0, 0, 320, 60).click().add(
                        view(SETTINGS, "TextView", 60, 0, 320, 60).text("5 minutes"),
                        view(SETTINGS, "RadioButton", 0, 0, 60, 60).check(false)),
                view(SETTINGS, "Button", 0, 60, 160, 100).text("Bold").id("bold").click(),
                view(SETTINGS, "TextView", 0, 100, 320, 140).text("System Languages"),
                view(SETTINGS, "EditText", 0, 140, 320, 180).edit().hint("Search settings").showingHint(),
                view(SETTINGS, "ImageButton", 0, 180, 40, 220).desc("Back").click(),
                view(SETTINGS, "TextView", 0, 220, 320, 260).text("Twice"), view(SETTINGS, "TextView", 0, 260, 320, 300).text("Twice")));
        assertEquals("The text is on a node of class LinearLayout, not RadioButton: leave out class.",
                advice(a, "{\"text\":\"5 minutes\",\"class\":\"RadioButton\"}"));
        assertEquals("the class of the row and the text of its label", "android.widget.LinearLayout@0",
                resolve(a, "{\"text\":\"5 minutes\",\"class\":\"LinearLayout\"}"));
        assertEquals("The text_regex is on a node of class LinearLayout, not RadioButton: leave out class.",
                advice(a, "{\"text_regex\":\"^5 min\",\"class\":\"RadioButton\"}"));
        assertEquals("text_regex is case-sensitive; begin it with (?i).", advice(a, "{\"text_regex\":\"^System languages\"}"));
        assertEquals("It is the text, not the description: use {\"text\":\"Bold\"}.", advice(a, "{\"desc\":\"Bold\"}"));
        assertEquals("It is the text, not the description: use {\"text\":\"bold\",\"res_id\":\"bold\",\"clickable\":true}.",
                advice(a, "{\"desc\":\"bold\",\"res_id\":\"bold\",\"clickable\":true}"));
        assertEquals("It is the hint, not the text: use {\"hint\":\"Search settings\"}.", advice(a, "{\"text\":\"Search settings\"}"));
        assertEquals("It is the description, not the hint: use {\"desc\":\"Back\"}.", advice(a, "{\"hint\":\"Back\"}"));
        for (String usual : new String[] {"{\"text\":\"Italic\"}", "{\"desc\":\"Bol\"}", "{\"desc\":\"Twice\"}",
                "{\"desc\":\"Bold\",\"res_id\":\"italic\"}", "{\"text_regex\":\"^Languages\"}", "{\"class\":\"CheckBox\"}",
                "{\"text\":\"Italic\",\"class\":\"Button\"}", "{\"text_regex\":\".\",\"class\":\"CheckBox\"}", "{\"desc\":\"Bold\",\"index\":1,\"within\":\"#nowhere\"}"}) {
            assertEquals(usual, null, advice(a, usual));
        }
    }

    /** The text is of something in what has the res_id, and no line of the tree shows the two together. */
    @Test
    public void aFailedClickSaysThatTheResIdIsOfTheCard() throws Exception {
        String p = "org.files", advice = "The text is on another node than this res_id: leave out res_id.";
        A11y a = new A11y();
        a.app("Files", view(p, "FrameLayout", 0, 0, 320, 470).id("files").add(
                view(p, "Button", 0, 0, 320, 40).text("Sort").id("sort").click(),
                view(p, "androidx.cardview.widget.CardView", 0, 40, 320, 140).id("item_root").click().longClick().add(
                        view(p, "TextView", 60, 40, 320, 90).text("Pictures").id("title"), view(p, "TextView", 60, 90, 320, 140).text("3 items")),
                view(p, "androidx.cardview.widget.CardView", 0, 140, 320, 240).id("item_root").click().longClick().add(
                        view(p, "TextView", 60, 140, 320, 240).text("Music").id("title"))));
        assertEquals(advice, advice(a, "{\"text\":\"Pictures\",\"res_id\":\"files\"}"));
        assertEquals(advice.replace("text ", "text_regex "), advice(a, "{\"text_regex\":\"^Pict\",\"res_id\":\"files\"}"));
        assertEquals("two texts can be meant", null, advice(a, "{\"text_regex\":\"i\",\"res_id\":\"files\"}"));
        assertEquals("The text is on a node of class CardView, not TextView: leave out class.",
                advice(a, "{\"text\":\"Music\",\"res_id\":\"item_root\",\"class\":\"TextView\"}"));
        assertEquals("the advice is right", "androidx.cardview.widget.CardView@140", resolve(a, "{\"text\":\"Music\",\"res_id\":\"item_root\"}"));
        assertEquals("the advice is right", "androidx.cardview.widget.CardView@40", resolve(a, "{\"text\":\"Pictures\"}"));
        assertEquals("the class, as before", "The text is on a node of class CardView, not Button: leave out class.",
                advice(a, "{\"text\":\"Pictures\",\"res_id\":\"title\",\"class\":\"Button\"}"));
        // The res_id is of something else, or not there: without it the click could go to another control.
        for (String usual : new String[] {"{\"text\":\"Pictures\",\"res_id\":\"sort\"}", "{\"text\":\"Sort\",\"res_id\":\"item_root\"}",
                "{\"text\":\"Pictures\",\"res_id\":\"save\"}", "{\"text\":\"Videos\",\"res_id\":\"item_root\"}", "{\"res_id\":\"save\"}"}) {
            assertEquals(usual, null, advice(a, usual));
        }
        // A heading that does nothing, and a tab with its words: without the res_id the click goes to the tab.
        a.clear().app("Files", view(p, "FrameLayout", 0, 0, 320, 470).add(
                view(p, "Button", 0, 0, 320, 40).text("Pictures").click(),
                view(p, "LinearLayout", 0, 40, 320, 140).id("header").add(view(p, "TextView", 60, 40, 320, 90).text("Pictures"))));
        assertEquals("android.widget.Button@0", resolve(a, "{\"text\":\"Pictures\"}"));
        assertEquals(null, advice(a, "{\"text\":\"Pictures\",\"res_id\":\"header\"}"));
    }

    /** The list of a file manager; a tree shows each row as CardView "Music | 3:06 PM" #item_root. */
    private static Node files(CharSequence other) {
        String p = "org.files";
        Node list = view(p, "ListView", 0, 40, 320, 440).id("list");
        CharSequence[][] rows = {{"Music videos", "2 items"}, {"Music", "3:06 PM"}, {"notes.txt", "97 B"}, {other, "3:06 PM"}};
        for (int i = 0; i < rows.length; i++) {
            int top = 40 + i * 100;
            Node name = view(p, "TextView", 60, top, 320, top + 50).id("title");
            name.info.setText(rows[i][0]);
            list.add(view(p, "androidx.cardview.widget.CardView", 0, top, 320, top + 100).id("item_root").click().longClick().add(
                    view(p, "ImageView", 0, top, 60, top + 100).desc(i == 2 ? "TXT document" : "Folder"), name,
                    view(p, "TextView", 60, top + 50, 320, top + 100).text(rows[i][1].toString()).id("details")));
        }
        list.kids().get(2).desc("Starred");
        return view(p, "FrameLayout", 0, 0, 320, 470).add(view(p, "EditText", 0, 0, 320, 40).edit().text("Search"), list);
    }

    /** One line of the tree shows the class and the res_id of a row with the texts in it: any of these together name the row. */
    @Test
    public void whatOneLineShowsNamesTheRow() throws Exception {
        A11y a = new A11y();
        a.app("Files", files("Videos"));
        String tree = a.service.captureScreen(new JSONObject()).getString("tree"), card = "androidx.cardview.widget.CardView@";
        assertTrue(tree, tree.contains("CardView \"Folder | Music | 3:06 PM\" #item_root"));
        assertTrue(tree, tree.contains("CardView \"TXT document | notes.txt | 97 B\" desc=\"Starred\" #item_root"));
        String[][] rows = {{"140", "{\"text\":\"Music\",\"res_id\":\"item_root\"}"}, {"140", "{\"text\":\"music\",\"class\":\"CardView\"}"},
                {"240", "{\"text\":\"notes\",\"res_id\":\"item_root\",\"class\":\"CardView\"}"},
                {"240", "{\"text\":\"txt document\",\"res_id\":\"item_root\",\"clickable\":true}"},
                {"240", "{\"text_regex\":\"notes[.]txt.*\",\"res_id\":\"item_root\"}"},
                {"240", "{\"text_regex\":\"^notes[.]txt$\",\"class\":\"CardView\"}"},
                {"240", "{\"text_regex\":\"^TXT.*97 B$\",\"res_id\":\"item_root\"}"},
                {"240", "{\"text\":\"notes.txt\",\"desc\":\"starred\"}"},
                {"240", "{\"text\":\"TXT document | notes.txt | 97 B\",\"desc\":\"Starred\",\"res_id\":\"item_root\",\"class\":\"CardView\"}"},
                {"140", "{\"text\":\"Music\",\"res_id\":\"item_root\",\"within\":\"#list\"}"}};
        for (String[] row : rows) {
            assertEquals(row[1], card + row[0], resolve(a, row[1]));
            assertEquals(row[1], card + row[0], resolve(a, row[1], true));
            JSONObject found = find(a, row[1]), waited = waitNow(a, row[1]);
            assertEquals(row[1], 1, found.getInt("count"));
            assertEquals(row[1], "item_root", found.getJSONArray("matches").getJSONObject(0).getString("res_id"));
            assertTrue(row[1], waited.getBoolean("matched"));
            assertEquals(row[1], "item_root", waited.getJSONObject("match").getString("res_id"));
            JSONObject gone = waitNow(a, new JSONObject(row[1]).put("gone", true).toString());
            assertFalse(row[1] + gone, gone.getBoolean("gone") || gone.getBoolean("matched"));
        }
        assertTrue("exactly one label", waitNow(a, "{\"text\":\"Music\",\"res_id\":\"item_root\",\"exact\":true}").getBoolean("matched"));
        assertFalse("a part of one", waitNow(a, "{\"text\":\"notes\",\"res_id\":\"item_root\",\"exact\":true}").getBoolean("matched"));
        // What until_text answers as its match can be asked for as it is.
        JSONObject match = a.service.scroll(new JSONObject("{\"until_text\":\"notes.txt\"}"), android.os.SystemClock.uptimeMillis() + 20_000).getJSONObject("match");
        assertEquals(match.toString(), card + "240", resolve(a, new JSONObject().put("text", match.getString("text"))
                .put("res_id", match.getString("res_id")).put("class", match.getString("class")).toString()));
        JSONArray in = find(a, "{\"res_id\":\"details\",\"within\":{\"text\":\"notes.txt\",\"res_id\":\"item_root\"}}").getJSONArray("matches");
        assertEquals("in a row that is named so", "97 B", in.length() == 1 ? in.getJSONObject(0).getString("text") : in.toString());

        assertEquals("labels of two rows", "ambiguous_selector", resolve(a, "{\"text\":\"3:06 PM\",\"res_id\":\"item_root\"}"));
        for (String other : new String[] {"{\"text\":\"Music\",\"res_id\":\"list\"}", "{\"text\":\"notes.txt\",\"class\":\"ImageView\"}",
                "{\"text\":\"Music\",\"desc\":\"Starred\"}", "{\"text\":\"Music\",\"res_id\":\"item_root\",\"editable\":true}",
                "{\"text\":\"Pictures\",\"res_id\":\"item_root\"}", "{\"text_regex\":\"^music$\",\"res_id\":\"item_root\"}"}) {
            assertEquals(other, "no_match", resolve(a, other));
            assertTrue(other, waitNow(a, new JSONObject(other).put("gone", true).toString()).getBoolean("gone"));
        }
        BridgeException e = assertThrows(BridgeException.class, () -> a.service.typeText(
                new JSONObject("{\"target\":{\"text\":\"Music\",\"res_id\":\"item_root\"},\"text\":\"x\"}"), android.os.SystemClock.uptimeMillis() + 20_000));
        assertEquals("nothing is typed into a row", "not_editable not_sent", e.code + " " + e.outcome);

        // A row that says it itself comes first.
        a.clear().app("Files", view("org.files", "FrameLayout", 0, 0, 320, 470).add(files("Videos"),
                view("org.files", "androidx.cardview.widget.CardView", 0, 440, 320, 470).id("item_root").click().text("Music")));
        assertEquals(card + "440", resolve(a, "{\"text\":\"Music\",\"res_id\":\"item_root\"}"));
    }

    /** A wait asks again and again: the tree of all rows is made only when one of them can be meant. */
    @Test
    public void rowsAreReadOnlyWhenOneHasTheOtherKeys() throws Exception {
        Slow text = new Slow("Videos", 0, FOREVER);
        A11y a = new A11y();
        a.app("Files", files(text));
        waitNow(a, "{\"text\":\"Nowhere\",\"timeout_ms\":0}");
        int[] reads = new int[5];
        String[] all = {"\"text\":\"Nowhere\",\"clickable\":true", "\"text\":\"Nowhere\",\"res_id\":\"title\"", "\"text\":\"Nowhere\",\"class\":\"TextView\"",
                "\"text_regex\":\"Nowhere\",\"desc\":\"nothing\"", "\"text\":\"Nowhere\",\"res_id\":\"item_root\""};
        for (int i = 0; i < all.length; i++) {
            text.reads = 0;
            assertTrue(waitNow(a, "{" + all[i] + ",\"gone\":true}").getBoolean("gone"));
            reads[i] = text.reads;
        }
        for (int i = 1; i < 4; i++) assertEquals(all[i], reads[0], reads[i]);
        assertTrue("the rows are looked at: " + java.util.Arrays.toString(reads), reads[4] > reads[0]);
    }

    /** A page of a web view: each link has its text in a node of its own that takes a long press, too. */
    @Test
    public void aLinkAndItsTextAreOneTarget() throws Exception {
        String p = WEB, v = "android.view.View";
        Node rows = view(p, "ListView", 0, 120, 320, 240).add(
                view(p, v, 0, 120, 320, 180).click().longClick().add(
                        view(p, v, 10, 130, 100, 170).desc("Report").click().longClick().add(
                                view(p, "TextView", 10, 130, 100, 170).text("Report").longClick())),
                view(p, v, 0, 180, 320, 240).click().longClick().add(
                        view(p, v, 10, 190, 100, 230).desc("Invoice").click().longClick().add(
                                view(p, "TextView", 10, 190, 100, 230).text("Invoice").longClick()),
                        view(p, "TextView", 110, 190, 200, 230).text("March")));
        Node page = view(p, "android.webkit.WebView", 0, 0, 320, 470).scroll().add(
                // A link as wide as the page, and a heading around a link.
                view(p, v, 0, 0, 320, 40).desc("Terms").click().longClick().add(
                        view(p, "TextView", 0, 10, 60, 30).text("Terms").longClick()),
                view(p, v, 0, 40, 320, 80).text("News").click().longClick().add(
                        view(p, v, 0, 41, 60, 79).desc("News").click().longClick().add(
                                view(p, "TextView", 0, 42, 60, 78).text("News").longClick())),
                view(p, v, 0, 80, 100, 120).desc("Open").click().add(view(p, "TextView", 0, 80, 100, 120).text("Open")),
                view(p, v, 100, 80, 200, 120).desc("Open").click().add(view(p, "TextView", 100, 80, 200, 120).text("Open")),
                rows);
        A11y a = new A11y();
        a.app("News", view(p, "FrameLayout", 0, 0, 320, 470).add(page));
        String[][] cases = {{"Terms", v + "@0", "android.widget.TextView@10"}, {"News", v + "@41", "android.widget.TextView@42"},
                {"Report", v + "@130", "android.widget.TextView@130"}, {"Invoice", v + "@190", "android.widget.TextView@190"},
                {"March", v + "@180", v + "@180"}};
        for (String[] c : cases) {
            assertEquals(c[0], c[1], resolve(a, "{\"text\":\"" + c[0] + "\"}"));
            assertEquals("long " + c[0], c[2], resolve(a, "{\"text\":\"" + c[0] + "\"}", true));
        }
        assertEquals("two links are two", "ambiguous_selector", resolve(a, "{\"text\":\"Open\"}"));
        assertEquals(v + "@80", resolve(a, "{\"text\":\"Open\",\"index\":1}"));
        assertEquals("no_match", resolve(a, "{\"text\":\"Open\",\"index\":2}"));
    }

    /** A text the app takes ms to give, until it has caught up (an uptime). */
    private static final class Slow implements CharSequence {
        private final String text;
        private long ms, until;
        /** How often it was read, and how often it is given at once before it becomes slow. */
        private int reads, quick;

        Slow(String text, long ms, long until) {
            this.text = text;
            this.ms = ms;
            this.until = until;
        }

        @Override public int length() { return text.length(); }
        @Override public char charAt(int i) { return text.charAt(i); }
        @Override public CharSequence subSequence(int from, int to) { return text.subSequence(from, to); }
        @Override public String toString() {
            if (++reads > quick && android.os.SystemClock.uptimeMillis() < until) {
                org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(ms));
            }
            return text;
        }
    }

    private static final long FOREVER = Long.MAX_VALUE;

    /** Two equal buttons, with something between them that is slow until the app has caught up. */
    private static A11y busy(long ms, long until) {
        return busy(ms, until, 1);
    }

    /** @param before how many of the buttons come before that */
    private static A11y busy(long ms, long until, int before) {
        Node root = view(WEB, "FrameLayout", 0, 0, 320, 470).add(view(WEB, "Button", 0, 0, 320, 40).text("Delete").click());
        if (before > 1) root.add(view(WEB, "Button", 0, 160, 320, 200).text("Delete").click());
        for (int i = 0; i < 6; i++) {
            Node slow = view(WEB, "TextView", 0, 40, 320, 80);
            slow.info.setText(new Slow("Row " + i, ms, until));
            root.add(slow);
        }
        A11y a = new A11y();
        a.app("Files", root.add(view(WEB, "Button", 0, 80, 320, 120).text("Delete").click(),
                view(WEB, "Button", 0, 120, 320, 160).text("Rename").click()));
        return a;
    }

    private static long in(long ms) {
        return android.os.SystemClock.uptimeMillis() + ms;
    }

    /** What an app did not show in time is neither missing nor the only one of its kind. */
    @Test
    public void anAppThatDoesNotAnswerIsAskedAgainAndThenNamedSlow() throws Exception {
        String[] all = {"{\"text\":\"Rename\"}", "{\"text\":\"Delete\"}", "{\"text\":\"Delete\",\"index\":1}",
                "{\"text\":\"Delete\",\"within\":\"#list\"}"};
        String[] answered = {"android.widget.Button@120", "ambiguous_selector", "android.widget.Button@80", "no_match"};
        for (int i = 0; i < all.length; i++) {
            assertEquals(all[i], answered[i], resolve(busy(3000, in(1000)), all[i]));
            assertEquals(all[i], "app_slow", resolve(busy(3000, FOREVER), all[i]));
        }
        try {
            target(busy(3000, FOREVER), all[0], false);
            fail();
        } catch (BridgeException e) {
            assertEquals(BridgeException.NOT_SENT, e.outcome);
            assertTrue(e.getMessage(), e.getMessage().contains("only part of the screen was read"));
            assertFalse("reading it once more takes as long", e.attachScreen);
        }
    }

    /** A page that takes longer to read than one look lasts is read to its end by the second. */
    @Test
    public void theSecondLookTakesTheTimeTheCallHas() throws Exception {
        assertEquals("the first look saw only one", "ambiguous_selector", resolve(busy(600, FOREVER), "{\"text\":\"Delete\"}"));
        assertEquals("android.widget.Button@80", resolve(busy(600, FOREVER), "{\"text\":\"Delete\",\"index\":1}"));
        assertEquals("android.widget.Button@120", resolve(busy(600, FOREVER), "{\"text\":\"Rename\"}"));
        JSONObject all = find(busy(600, FOREVER), "{\"text\":\"Delete\"}");
        assertEquals(2, all.getInt("count"));
        assertFalse(all.toString(), all.has("truncated") || all.has("app_slow"));
    }

    /** Which of them index means is not known when there may be another one before it. */
    @Test
    public void oneOfSeveralIsNotPressedWhileTheRestIsUnknown() throws Exception {
        A11y a = busy(3000, FOREVER);
        assertEquals("app_slow", resolve(a, "{\"text\":\"Delete\",\"index\":0}"));
        assertEquals("what is known to be two stays ambiguous", "ambiguous_selector", resolve(busy(3000, FOREVER, 2), "{\"text\":\"Delete\"}"));
    }

    /** The time can also run out between two places that within names. */
    @Test
    public void aSearchThatEndsBetweenTwoPlacesHasSeenOnlyOne() throws Exception {
        for (boolean slow : new boolean[] {false, true}) {
            Slow last = new Slow("Row", 0, FOREVER);
            Node end = view(WEB, "TextView", 0, 40, 320, 80);
            end.info.setText(last);
            A11y a = new A11y();
            a.app("Files", view(WEB, "FrameLayout", 0, 0, 320, 470).add(
                    view(WEB, "LinearLayout", 0, 0, 320, 80).id(WEB + ":id/card").add(
                            view(WEB, "Button", 0, 0, 320, 40).text("Delete").click(), end),
                    view(WEB, "LinearLayout", 0, 80, 320, 160).id(WEB + ":id/card").add(
                            view(WEB, "Button", 0, 80, 320, 120).text("Delete").click())));
            // As often as it is read while within is looked for: a search that finds nothing looks twice.
            assertEquals("no_match", resolve(a, "{\"text\":\"Delete\",\"within\":{\"res_id\":\"nowhere\"}}"));
            last.quick = last.reads;
            if (slow) last.ms = 8000;
            assertEquals(slow ? "app_slow" : "ambiguous_selector", resolve(a, "{\"text\":\"Delete\",\"within\":{\"res_id\":\"card\"}}"));
        }
    }

    /** More nodes than a search looks at: what was found counts, and find says that there may be more. */
    @Test
    public void aPageWithTooManyNodesCanBeUsed() throws Exception {
        Node root = view(WEB, "FrameLayout", 0, 0, 320, 470).add(view(WEB, "Button", 0, 0, 320, 40).text("Delete").click());
        for (int i = 0; i <= PhoneAccessibilityService.MAX_VISIT; i++) root.add(view(WEB, "View", 0, 40, 320, 80));
        A11y a = new A11y();
        a.app("Files", root);
        assertEquals("android.widget.Button@0", resolve(a, "{\"text\":\"Delete\"}"));
        JSONObject some = find(a, "{\"text\":\"Delete\"}");
        assertEquals(1, some.getInt("count"));
        assertTrue(some.toString(), some.getBoolean("truncated"));
        assertFalse(some.toString(), some.has("app_slow"));
        JSONObject none = find(a, "{\"text\":\"Archive\"}");
        assertEquals(none.toString(), 0, none.getInt("count"));
        assertTrue(none.toString(), none.getString("hint").contains("holds more than one search looks at"));
    }

    /** Of a wide table Android calls the columns beside the view visible too: they do not take the place of the rows below. */
    @Test
    public void aCellOfAWideTableIsFound() throws Exception {
        Node table = view(WEB, "GridView", 0, 0, 320, 470);
        int cells = 0;
        for (int row = 1; row <= 45; row++) {
            for (int col = 1; col <= 60; col++, cells++) {
                Node cell = view(WEB, "View", Math.min(col, 40) * 8 - 8, row * 10 - 10, Math.min(col, 40) * 8, row * 10).text(row + "." + col);
                cell.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "cell");
                cell.info.getExtras().putBoolean("AccessibilityNodeInfo.offscreen", col > 40);
                table.add(cell);
            }
        }
        assertTrue(cells > PhoneAccessibilityService.MAX_VISIT);
        A11y a = new A11y();
        a.app("Files", view(WEB, "WebView", 0, 0, 320, 470).add(table));
        JSONObject r = find(a, "{\"text\":\"44.39\"}");
        assertEquals(r.toString(), 1, r.getInt("count"));
        assertFalse(r.toString(), r.optBoolean("truncated"));
    }

    @Test
    public void aTreeAndAPictureSayThatTheAppWasSlow() throws Exception {
        JSONObject tree = busy(3000, FOREVER).service.getTree(new JSONObject()).getJSONObject("screen");
        assertTrue(tree.toString(), tree.getBoolean("truncated") && tree.getBoolean("app_slow"));
        tree = busy(0, FOREVER).service.getTree(new JSONObject()).getJSONObject("screen");
        assertFalse(tree.toString(), tree.getBoolean("truncated") || tree.has("app_slow"));

        TestApp.prefs().edit().putBoolean(Prefs.KEY_SENSITIVE_GUARD, true).putString(Prefs.KEY_GUARD_APPS, "com.x8bit.bitwarden").commit();
        BridgeException e = assertThrows(BridgeException.class, () -> busy(3000, FOREVER).service.guardPixels());
        assertEquals("app_slow", e.code);
        assertFalse(e.getMessage(), e.getMessage().contains("holds too much"));
        busy(600, FOREVER).service.guardPixels(); // 3.6 s
    }

    /** What a scroll or a list may have missed: the text is not said to be nowhere, and the list not to be whole. */
    @Test
    public void aLoopSaysThatItSawOnlyAPart() throws Exception {
        SlowApps.startClock();
        try {
            loops();
        } finally {
            SlowApps.stopClock();
        }
    }

    private static void loops() throws Exception {
        JSONObject r = list(busy(3000, FOREVER)).service.scroll(
                new JSONObject("{\"until_text\":\"Rename\",\"max_scrolls\":1,\"return_tree\":false,\"settle\":\"none\"}"), in(20_000));
        assertFalse(r.toString(), r.getBoolean("found"));
        assertTrue(r.toString(), r.getBoolean("app_slow"));
        r = list(busy(0, FOREVER)).service.scroll(
                new JSONObject("{\"until_text\":\"Nowhere\",\"max_scrolls\":1,\"return_tree\":false,\"settle\":\"none\"}"), in(20_000));
        assertFalse(r.toString(), r.getBoolean("found") || r.has("app_slow"));

        assertThrows(Ask.AppSlow.class, () -> list(busy(3000, FOREVER)).service.readList(
                new JSONObject("{\"within\":{\"text\":\"Rename\"},\"max_scrolls\":0}"), in(45_000)));
    }

    /** Makes the page a list that can go on. */
    private static A11y list(A11y a) {
        AccessibilityNodeInfo root = a.service.getRootInActiveWindow();
        root.setScrollable(true);
        root.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
        return a;
    }

    @Test
    public void aSecondLookStaysInsideTheCall() throws Exception {
        A11y a = busy(3000, FOREVER);
        PhoneAccessibilityService.instance = a.service;
        long start = in(0);
        JSONObject r = new RpcDispatcher(a.service).dispatch("click",
                new JSONObject("{\"text\":\"Rename\",\"settle\":\"none\"}"), in(8000), "test", 0);
        assertEquals(r.toString(), "app_slow", r.getString("error_code"));
        assertEquals("not_sent", r.getString("outcome"));
        assertTrue("one look: " + (in(0) - start), in(0) - start < 8000);
        a = busy(3000, FOREVER);
        PhoneAccessibilityService.instance = a.service;
        r = new RpcDispatcher(a.service).dispatch("find", new JSONObject("{\"text\":\"Rename\"}"), in(15_000), "test", 0);
        assertEquals(r.toString(), "app_slow", r.getString("error_code"));
        assertFalse(r.toString(), r.has("outcome"));
    }

    @Test
    public void findSaysWhatItMayHaveMissed() throws Exception {
        JSONObject some = find(busy(3000, FOREVER), "{\"text\":\"Delete\"}");
        assertEquals(1, some.getInt("count"));
        assertTrue(some.toString(), some.getBoolean("truncated") && some.getBoolean("app_slow"));
        BridgeException none = assertThrows(BridgeException.class, () -> find(busy(3000, FOREVER), "{\"text\":\"Rename\"}"));
        assertEquals("app_slow", none.code);
        assertEquals("app_slow", assertThrows(BridgeException.class,
                () -> find(busy(3000, FOREVER), "{\"text\":\"Delete\",\"index\":1}")).code);
        // The tree and a first look take this long.
        JSONObject all = find(busy(3000, in(4000)), "{\"text\":\"Delete\"}");
        assertEquals(2, all.getInt("count"));
        assertFalse(all.toString(), all.has("truncated") || all.has("app_slow"));
    }

    /** The app stops answering for good between the two looks: what the first one saw is there all the same. */
    @Test
    public void findKeepsWhatTheFirstLookSaw() throws Exception {
        Slow early = new Slow("Early", 0, FOREVER), late = new Slow("Late", 0, FOREVER);
        Node top = view(WEB, "TextView", 0, 0, 320, 40), end = view(WEB, "TextView", 0, 80, 320, 120);
        top.info.setText(early);
        end.info.setText(late);
        A11y a = new A11y();
        a.app("Files", view(WEB, "FrameLayout", 0, 0, 320, 470).add(top,
                view(WEB, "Button", 0, 40, 320, 80).text("Delete").click(), end, view(WEB, "View", 0, 120, 320, 160)));
        find(a, "{\"text\":\"Delete\"}"); // a tree and one look
        early.quick = 2 * early.reads;
        early.ms = 8000;
        late.ms = 3000;
        a.service.noteInput();
        JSONObject r = find(a, "{\"text\":\"Delete\"}");
        assertTrue("slow in the second look only: " + early.reads, early.reads > early.quick);
        assertEquals(1, r.getInt("count"));
        assertTrue(r.toString(), r.getBoolean("truncated") && r.getBoolean("app_slow"));
    }

    @Test
    public void aWaitThatSawOnlyAPartLooksOnceMore() throws Exception {
        String[] here = {"{\"text\":\"Rename\"}", "{\"text\":\"Rename\",\"class\":\"Button\"}"};
        String[] gone = {"{\"text\":\"Upload\",\"gone\":true}", "{\"text\":\"Upload\",\"class\":\"Button\",\"gone\":true}",
                "{\"text_gone\":\"Upload\"}"};
        for (String[] list : new String[][] {here, gone}) {
            for (String c : list) {
                JSONObject p = new JSONObject(c).put("timeout_ms", 1000).put("return_tree", false);
                JSONObject r = busy(3000, in(1000)).service.waitFor(p, in(20_000));
                assertTrue(c + r, r.getBoolean("matched"));
                assertFalse(c + r, r.has("app_slow"));
                r = busy(3000, FOREVER).service.waitFor(p, in(20_000));
                assertFalse(c + r, r.getBoolean("matched"));
                assertTrue(c + r, r.getBoolean("app_slow"));
                long start = in(0);
                r = busy(3000, FOREVER).service.waitFor(p.put("return_tree", true), in(9000));
                assertTrue(c + r, r.getBoolean("app_slow"));
                assertTrue("in time: " + (in(0) - start), in(0) - start < 9000);
            }
        }
        // An app that answers is not slow because the wait ends in the middle of a look.
        JSONObject r = busy(100, FOREVER).service.waitFor(new JSONObject(
                "{\"text\":\"Italic\",\"clickable\":true,\"timeout_ms\":1000,\"return_tree\":false}"), in(20_000));
        assertFalse(r.toString(), r.getBoolean("matched") || r.has("app_slow"));
    }

    private static final String[] GONE = {"{\"text_gone\":\"Uploading\"}", "{\"text\":\"Uploading\",\"gone\":true}",
            "{\"text\":\"Uploading\",\"class\":\"TextView\",\"gone\":true}", "{\"text\":\"Settings\",\"text_gone\":\"Uploading\"}"};

    private static JSONObject waitNow(A11y a, String params) throws Exception {
        return a.service.waitFor(new JSONObject(params).put("timeout_ms", 0).put("return_tree", false),
                android.os.SystemClock.uptimeMillis() + 20_000);
    }

    /** With the display off only a system bar can be read, and what is not in it is neither gone nor missing. */
    @Test
    public void nothingIsGoneFromAScreenThatIsOff() throws Exception {
        A11y a = new A11y();
        Node app = view(SETTINGS, "FrameLayout", 0, 0, 320, 470).add(
                view(SETTINGS, "TextView", 0, 40, 320, 80).text("Settings"),
                view(SETTINGS, "TextView", 0, 80, 320, 120).text("Uploading now"));
        a.app("Settings", app);
        for (String gone : GONE) assertFalse(gone, waitNow(a, gone).getBoolean("matched"));
        a.clear().window(AccessibilityWindowInfo.TYPE_SYSTEM, "Taskbar", new Rect(0, 440, 320, 470),
                view("com.android.launcher3", "FrameLayout", 0, 440, 320, 470).add(
                        view("com.android.launcher3", "TextView", 0, 440, 320, 470).text("Settings")));
        for (String gone : GONE) assertTrue(gone, waitNow(a, gone).getBoolean("matched"));

        PowerManager power = a.service.getSystemService(PowerManager.class);
        shadowOf(power).setIsInteractive(false);
        try {
            for (String gone : GONE) {
                assertEquals(gone, "screen_off", assertThrows(BridgeException.class, () -> waitNow(a, gone)).code);
            }
            for (String there : new String[] {"{\"text\":\"Uploading\"}", "{\"text\":\"Uploading\",\"class\":\"TextView\"}"}) {
                assertEquals(there, "screen_off", assertThrows(BridgeException.class, () -> waitNow(a, there)).code);
            }
            assertEquals("screen_off", assertThrows(BridgeException.class,
                    () -> a.service.find(new JSONObject("{\"text\":\"Uploading\"}"))).code);
            // What can be read there counts, as on an always-on display.
            assertTrue(waitNow(a, "{\"text\":\"Settings\"}").getBoolean("matched"));
            assertEquals(1, a.service.find(new JSONObject("{\"text\":\"Settings\"}")).getInt("count"));
            assertFalse(a.service.captureScreen(new JSONObject()).has("error"));
            a.clear().window(AccessibilityWindowInfo.TYPE_APPLICATION, "Settings", new Rect(0, 0, 320, 470), null);
            assertEquals("screen_off", a.service.captureScreen(new JSONObject()).getString("error"));
            assertEquals("screen_off", assertThrows(BridgeException.class,
                    () -> a.service.find(new JSONObject("{\"text\":\"Uploading\"}"))).code);
        } finally {
            shadowOf(power).setIsInteractive(true);
        }
        // Between two screens there can be none to read for a moment.
        a.clear();
        for (String gone : GONE) assertFalse(gone, waitNow(a, gone).getBoolean("matched"));
    }

    /** A look that ran out of time saw only a part of the screen. */
    @Test
    public void nothingIsGoneFromAScreenThatWasNotReadToTheEnd() throws Exception {
        A11y a = new A11y();
        Node slow = view(SETTINGS, "TextView", 0, 40, 320, 80);
        slow.info.setText(new Slow("Slow", 3000, FOREVER));
        a.app("Settings", view(SETTINGS, "FrameLayout", 0, 0, 320, 470).add(slow,
                view(SETTINGS, "TextView", 0, 80, 320, 120).text("Uploading now")));
        for (String gone : GONE) assertFalse(gone, waitNow(a, gone).getBoolean("matched"));
    }

    @Test
    public void waitTakesASelector() throws Exception {
        A11y a = new A11y();
        Node field = view(CLOCK, "EditText", 16, 300, 300, 340).edit().text("7:45").hint("Label").id(CLOCK + ":id/label");
        Node root = alarms().add(field);
        a.app("Clock", root);
        long deadline = android.os.SystemClock.uptimeMillis() + 20_000;
        JSONObject w = a.service.waitFor(new JSONObject(
                "{\"desc\":\"Expand\",\"within\":\"8:30\",\"timeout_ms\":0,\"return_tree\":false}"), deadline);
        assertTrue(w.toString(), w.getBoolean("matched"));
        assertEquals("ImageButton", w.getJSONObject("match").getString("class"));
        assertTrue(a.service.waitFor(new JSONObject("{\"res_id\":\"onoff\",\"timeout_ms\":0,\"return_tree\":false}"),
                deadline).getBoolean("matched"));
        assertTrue("text_regex", a.service.waitFor(new JSONObject(
                "{\"text_regex\":\"8:3[0-9]\",\"timeout_ms\":0,\"return_tree\":false}"), deadline).getBoolean("matched"));
        assertFalse("exact with a substring", a.service.waitFor(new JSONObject(
                "{\"text\":\"8:30\",\"class\":\"TextView\",\"exact\":true,\"timeout_ms\":0,\"return_tree\":false}"),
                deadline).getBoolean("matched"));
        assertFalse(a.service.waitFor(new JSONObject("{\"desc\":\"Collapse\",\"timeout_ms\":0,\"return_tree\":false}"),
                deadline).getBoolean("matched"));
        // Plain text still ignores input fields; a key that names the field finds it.
        a.clear().app("Clock", view(CLOCK, "FrameLayout", 0, 0, 320, 470).add(
                view(CLOCK, "EditText", 16, 300, 300, 340).edit().text("Bedtime").hint("Label").id(CLOCK + ":id/label")));
        assertFalse(a.service.waitFor(new JSONObject("{\"text\":\"Bedtime\",\"timeout_ms\":0,\"return_tree\":false}"),
                deadline).getBoolean("matched"));
        assertTrue(a.service.waitFor(new JSONObject(
                "{\"text\":\"Bedtime\",\"hint\":\"Label\",\"timeout_ms\":0,\"return_tree\":false}"), deadline).getBoolean("matched"));
        try {
            a.service.waitFor(new JSONObject("{\"within\":\"#list\"}"), deadline);
            fail("within alone names nothing to wait for");
        } catch (BridgeException e) {
            assertEquals("invalid_args", e.code);
        }
        try {
            a.service.waitFor(new JSONObject("{\"text_regex\":\"(\"}"), deadline);
            fail("a bad pattern is refused");
        } catch (BridgeException e) {
            assertEquals("invalid_regex", e.code);
        }
    }

    @Test
    public void readListSkipsTheAppBarAroundAList() throws Exception {
        String p = SETTINGS;
        Node list = view(p, "androidx.recyclerview.widget.RecyclerView", 0, 120, 320, 470).scroll().id(p + ":id/recycler_view");
        String[] titles = {"Network & internet", "Connected devices", "Apps", "Notifications", "Battery"};
        for (int i = 0; i < titles.length; i++) {
            int top = 120 + i * 60;
            list.add(view(p, "LinearLayout", 0, top, 320, top + 60).click().add(
                    view(p, "TextView", 16, top + 5, 300, top + 30).text(titles[i]).id("android:id/title"),
                    view(p, "TextView", 16, top + 30, 300, top + 55).text("Summary " + i).id("android:id/summary")));
        }
        // The largest scrollable holds the app bar and the frame around the list.
        Node outer = view(p, "androidx.coordinatorlayout.widget.CoordinatorLayout", 0, 0, 320, 470).scroll().add(
                view(p, "com.google.android.material.appbar.AppBarLayout", 0, 0, 320, 120).id(p + ":id/app_bar").add(
                        view(p, "TextView", 16, 60, 300, 110).text("Settings").id(p + ":id/collapsing_title"),
                        view(p, "ImageButton", 270, 10, 310, 50).desc("Search settings").click()),
                view(p, "FrameLayout", 0, 120, 320, 470).id(p + ":id/content_frame").add(list));
        A11y a = new A11y();
        a.app("Settings", view(p, "FrameLayout", 0, 0, 320, 470).add(outer));
        long deadline = android.os.SystemClock.uptimeMillis() + 45_000;
        JSONObject r = a.service.readList(new JSONObject("{\"max_scrolls\":0}"), deadline);
        JSONArray items = r.getJSONArray("items");
        assertEquals(r.toString(), 5, items.length());
        assertEquals("Network & internet | Summary 0", items.getJSONObject(0).getString("text"));
        assertEquals("LinearLayout", items.getJSONObject(0).getString("class"));
        assertFalse(r.toString().contains("Search settings"));

        JSONObject stop = a.service.readList(new JSONObject("{\"max_scrolls\":3,\"stop_on_text\":\"Apps\"}"), deadline);
        assertEquals("stop_on_text", stop.getString("stopped_by"));
        assertEquals(5, stop.getJSONArray("items").length());

        // Naming the frame around the list reads the same rows.
        JSONObject framed = a.service.readList(new JSONObject("{\"max_scrolls\":0,\"within\":\"#content_frame\"}"), deadline);
        assertEquals(5, framed.getJSONArray("items").length());
    }

    @Test
    public void readListOpensTallWrappers() throws Exception {
        String p = WEB;
        // A web page: the document and a #container far taller than the screen hold the rows.
        Node container = view(p, "android.view.View", 0, 0, 320, 3000).id("container");
        for (int i = 0; i < 12; i++) {
            int top = i * 60;
            Node text = view(p, "TextView", 10, top + 10, 300, top + 50).text("Result " + i);
            Node row = view(p, "android.view.View", 0, top, 320, top + 60).add(text);
            if (top + 60 > 470) {
                // A web page says of each node below the screen that it is not visible.
                row.invisible();
                text.invisible();
            }
            container.add(row);
        }
        Node doc = view(p, "android.view.View", 0, 0, 320, 3000).add(container);
        Node webView = view(p, "android.webkit.WebView", 0, 0, 320, 470).scroll().add(doc);
        A11y a = new A11y();
        a.app("Results", view(p, "FrameLayout", 0, 0, 320, 470).add(webView));
        long deadline = android.os.SystemClock.uptimeMillis() + 45_000;
        JSONObject r = a.service.readList(new JSONObject("{\"max_scrolls\":0}"), deadline);
        JSONArray items = r.getJSONArray("items");
        assertEquals(r.toString(), 7, items.length());
        assertEquals("Result 0", items.getJSONObject(0).getString("text"));
        assertEquals("Result 6", items.getJSONObject(6).getString("text"));

        // A ScrollView whose only child is a LinearLayout as tall as all its rows.
        Node column = view(SETTINGS, "LinearLayout", 0, 0, 320, 2400);
        for (int i = 0; i < 6; i++) {
            int top = i * 80;
            column.add(view(SETTINGS, "LinearLayout", 0, top, 320, top + 80).click().add(
                    view(SETTINGS, "TextView", 10, top + 10, 300, top + 70).text("Option " + i)));
        }
        Node header = view(SETTINGS, "TextView", 0, 0, 320, 40).text("About phone");
        Node scroll = view(SETTINGS, "ScrollView", 0, 40, 320, 470).scroll().add(
                view(SETTINGS, "LinearLayout", 0, 40, 320, 2400).add(column));
        a.clear().app("About", view(SETTINGS, "FrameLayout", 0, 0, 320, 470).add(header, scroll));
        JSONObject s = a.service.readList(new JSONObject("{\"max_scrolls\":0}"), deadline);
        assertEquals(s.toString(), 6, s.getJSONArray("items").length());
        assertEquals("Option 0", s.getJSONArray("items").getJSONObject(0).getString("text"));
    }

    private static int firstId(JSONObject found) throws Exception {
        return found.getJSONArray("matches").getJSONObject(0).getInt("node_id");
    }

    /** A view that changed in place keeps no old id: find gives it a new one and the old one is stale. */
    @Test
    public void findGivesANewIdToAViewThatChanged() throws Exception {
        A11y a = new A11y();
        Node label = view(CLOCK, "TextView", 16, 300, 300, 340).text("Snooze 5 min").id(CLOCK + ":id/snooze");
        a.app("Clock", alarms().add(label));
        int before = firstId(find(a, "{\"res_id\":\"snooze\"}"));
        assertEquals("ok", resolveId(a, before));
        label.text("Snooze 10 min");
        int after = firstId(find(a, "{\"res_id\":\"snooze\"}"));
        assertTrue("a changed view gets a new id", after != before);
        assertEquals("the same tree", before / 1000, after / 1000);
        assertEquals("ok", resolveId(a, after));
        assertEquals("stale_node", resolveId(a, before));
        assertEquals("an unchanged view keeps its id", after, firstId(find(a, "{\"res_id\":\"snooze\"}")));

        // A tree with too few ids left starts a fresh one rather than giving none.
        Object gen = ReflectionHelpers.getField(a.service, "current");
        java.util.List<Object> entries = ReflectionHelpers.getField(gen, "entries");
        while (entries.size() < 995) entries.add(null);
        int fresh = firstId(find(a, "{\"res_id\":\"snooze\"}"));
        assertTrue("a fresh tree: " + fresh, fresh > 0 && fresh / 1000 != after / 1000);
        assertEquals("ok", resolveId(a, fresh));
    }

    /** Two rows in one section of a list: the button of the neighbouring row is never taken. */
    @Test
    public void withinNeverTakesTheButtonOfANeighbouringRow() throws Exception {
        String p = CLOCK;
        Node list = view(p, "androidx.recyclerview.widget.RecyclerView", 0, 60, 320, 470).scroll();
        list.add(view(p, "android.view.ViewGroup", 0, 60, 320, 260).id(p + ":id/section").add(
                view(p, "android.view.ViewGroup", 0, 60, 320, 160).add(
                        view(p, "TextView", 16, 70, 200, 120).text("07:45"),
                        view(p, "TextView", 16, 120, 200, 150).text("Weekdays")),
                view(p, "android.view.ViewGroup", 0, 160, 320, 260).add(
                        view(p, "TextView", 16, 170, 200, 220).text("08:30"),
                        view(p, "Button", 220, 180, 310, 230).text("Delete").click())));
        A11y a = new A11y();
        a.app("Clock", view(p, "FrameLayout", 0, 0, 320, 470).add(list));
        assertEquals("07:45's row has no Delete", "no_match",
                resolve(a, "{\"text\":\"Delete\",\"within\":\"07:45\"}"));
        assertEquals("android.widget.Button@180",
                resolve(a, "{\"text\":\"Delete\",\"within\":\"08:30\"}"));
        try {
            a.service.click(new JSONObject("{\"text\":\"Delete\",\"within\":\"07:45\",\"return_tree\":false}"));
            fail("click must not reach the other row's button");
        } catch (BridgeException e) {
            assertEquals("no_match", e.code);
            assertEquals(BridgeException.NOT_SENT, e.outcome);
        }

        // Even when the neighbouring row has a different container class and carries only a button.
        Node list2 = view(p, "androidx.recyclerview.widget.RecyclerView", 0, 60, 320, 470).scroll();
        list2.add(view(p, "android.view.ViewGroup", 0, 60, 320, 260).id(p + ":id/section").add(
                view(p, "android.view.ViewGroup", 0, 60, 320, 160).add(
                        view(p, "TextView", 16, 70, 200, 120).text("07:45")),
                view(p, "LinearLayout", 0, 160, 320, 260).add(
                        view(p, "Button", 220, 180, 310, 230).text("Delete").click())));
        a.clear().app("Clock", view(p, "FrameLayout", 0, 0, 320, 470).add(list2));
        assertEquals("button-only neighbour row is never clicked", "no_match",
                resolve(a, "{\"text\":\"Delete\",\"within\":\"07:45\"}"));
    }

    /** A wrapper covering most of the screen inside a ScrollView does not hide the rows from within. */
    @Test
    public void withinClimbsThroughAScreenSizedWrapper() throws Exception {
        String p = SETTINGS;
        Node wrapper = view(p, "LinearLayout", 0, 40, 320, 470);
        String[] names = {"Wi-Fi", "Bluetooth"};
        for (int i = 0; i < names.length; i++) {
            int top = 40 + i * 80;
            wrapper.add(view(p, "LinearLayout", 0, top, 320, top + 80).add(
                    view(p, "TextView", 16, top + 10, 200, top + 70).text(names[i]),
                    view(p, "Switch", 240, top + 20, 300, top + 60).click().check(i == 0)));
        }
        A11y a = new A11y();
        a.app("Settings", view(p, "FrameLayout", 0, 0, 320, 470).add(
                view(p, "TextView", 0, 0, 320, 40).text("Connections"),
                view(p, "ScrollView", 0, 40, 320, 470).scroll().add(wrapper)));
        assertEquals("android.widget.Switch@140",
                resolve(a, "{\"class\":\"Switch\",\"within\":\"Bluetooth\"}"));
        assertEquals("android.widget.Switch@60",
                resolve(a, "{\"class\":\"Switch\",\"within\":\"Wi-Fi\"}"));
    }

    @Test
    public void invalidOptionsFailBeforeReadingOrDeliveringInput() {
        PhoneAccessibilityService ax = new A11y().service;
        long deadline = android.os.SystemClock.uptimeMillis() + 20_000;
        ThrowingRunnable[] bad = {
            () -> ax.getTree(new JSONObject("{\"max_nodes\":9}")),
            () -> ax.getTree(new JSONObject("{\"only_interactive\":\"true\"}")),
            () -> ax.find(new JSONObject("{\"text\":\"A\",\"max\":201}")),
            () -> ax.click(new JSONObject("{\"target\":{\"text\":\"A\",\"index\":null}}")),
            () -> ax.click(new JSONObject("{\"text\":\"A\",\"within\":{\"desc\":null,\"editable\":false}}")),
            () -> ax.typeText(new JSONObject("{\"text\":null,\"submit\":true}"), deadline),
            () -> ax.scroll(new JSONObject("{\"until_text\":\"A\",\"max_scrolls\":0}"), deadline),
            () -> ax.scroll(new JSONObject("{\"x1\":0,\"y1\":0,\"x2\":1,\"y2\":1,\"duration_ms\":49}"), deadline),
            () -> ax.drag(new JSONObject("{\"from_node_id\":1,\"to_node_id\":2,\"hold_ms\":null}")),
            () -> ax.pinch(new JSONObject("{\"scale\":2,\"center_x\":0.5,\"center_y\":1}")),
            () -> ax.pressKey(new JSONObject("{\"key\":\"enter\",\"repeat\":null}"), deadline),
            () -> ax.waitFor(new JSONObject("{\"text\":\"A\",\"timeout_ms\":10001}"), deadline),
            () -> ax.performGlobal(new JSONObject("{\"action\":\"wake\",\"return_tree\":null}")),
            () -> ax.readList(new JSONObject("{\"max_items\":501}"), deadline)
        };
        for (ThrowingRunnable call : bad) {
            assertEquals("invalid_args", assertThrows(BridgeException.class, call).code);
        }
    }

    /** A key that shows nothing (NBSP, hair space, zero-width characters) is refused, not matched everywhere. */
    @Test
    public void blankTextsAreRefused() throws Exception {
        A11y a = new A11y();
        a.app("Clock", alarms());
        long deadline = android.os.SystemClock.uptimeMillis() + 20_000;
        String[] blanks = {"\\u0085", "\\u00a0", "\\u200a\\u200b", "\\u200c\\u200d\\u2060\\ufeff", " \\u3000 "};
        for (String b : blanks) {
            String[] calls = {
                "find:{\"text\":\"" + b + "\",\"res_id\":\"onoff\"}",
                "find:{\"text\":\"" + b + "\"}",
                "find:{\"desc\":\"" + b + "\"}",
                "find:{\"hint\":\"" + b + "\"}",
                "click:{\"text\":\"" + b + "\"}",
                "click:{\"desc\":\"Expand\",\"within\":\"" + b + "\"}",
                "click:{\"desc\":\"Expand\",\"within\":{\"text\":\"" + b + "\"}}",
                "wait:{\"text\":\"" + b + "\",\"timeout_ms\":0}",
                "wait:{\"text\":\"Alarm\",\"within\":\"" + b + "\",\"timeout_ms\":0}",
                "wait:{\"text\":\"Alarm\",\"within\":{\"text\":\"" + b + "\"},\"timeout_ms\":0}",
                "wait:{\"text_gone\":\"" + b + "\",\"timeout_ms\":0}",
                "scroll:{\"until_text\":\"" + b + "\"}",
                "read_list:{\"stop_on_text\":\"" + b + "\"}",
                "read_list:{\"within\":\"" + b + "\"}",
                "read_list:{\"group_selector\":\"" + b + "\"}",
                "read_list:{\"item_res_id\":\"" + b + "\"}",
            };
            for (String c : calls) {
                String action = c.substring(0, c.indexOf(':'));
                JSONObject params = new JSONObject(c.substring(c.indexOf(':') + 1));
                try {
                    switch (action) {
                        case "find": a.service.find(params); break;
                        case "click": a.service.click(params); break;
                        case "wait": a.service.waitFor(params, deadline); break;
                        case "scroll": a.service.scroll(params, deadline); break;
                        default: a.service.readList(params, deadline);
                    }
                    fail(c + " was accepted");
                } catch (BridgeException e) {
                    assertEquals(c, "invalid_args", e.code);
                }
            }
        }
        // Explicit empty strings and wrong types for scope/filter parameters are refused too.
        String[] explicitEmpty = {
            "click:{\"desc\":\"Expand\",\"within\":\"\"}",
            "click:{\"desc\":\"Expand\",\"within\":42}",
            "wait:{\"text\":\"Alarm\",\"within\":\"\",\"timeout_ms\":0}",
            "wait:{\"text\":\"Alarm\",\"within\":42,\"timeout_ms\":0}",
            "read_list:{\"within\":\"\"}",
            "read_list:{\"group_selector\":\"\"}",
            "read_list:{\"item_res_id\":\"\"}",
            "read_list:{\"item_res_id\":42}",
        };
        for (String c : explicitEmpty) {
            String action = c.substring(0, c.indexOf(':'));
            JSONObject params = new JSONObject(c.substring(c.indexOf(':') + 1));
            try {
                switch (action) {
                    case "click": a.service.click(params); break;
                    case "wait": a.service.waitFor(params, deadline); break;
                    default: a.service.readList(params, deadline);
                }
                fail(c + " was accepted");
            } catch (BridgeException e) {
                assertEquals(c, "invalid_args", e.code);
            }
        }
    }

    /** One row left in a list is one item, however many labels it has; a wrapper of rows is opened. */
    @Test
    public void readListKeepsASingleRowWhole() throws Exception {
        String p = "com.example.chat";
        Node list = view(p, "androidx.recyclerview.widget.RecyclerView", 0, 40, 320, 470).scroll();
        list.add(view(p, "LinearLayout", 0, 40, 320, 160).add(
                view(p, "ImageView", 10, 50, 50, 90).desc("Profile").click(),
                view(p, "TextView", 60, 50, 300, 80).text("Alice"),
                view(p, "TextView", 60, 80, 300, 150).text("See you at seven, I will bring the tickets")));
        A11y a = new A11y();
        a.app("Chat", view(p, "FrameLayout", 0, 0, 320, 470).add(list));
        long deadline = android.os.SystemClock.uptimeMillis() + 45_000;
        JSONObject r = a.service.readList(new JSONObject("{\"max_scrolls\":0}"), deadline);
        assertEquals(r.toString(), 1, r.getJSONArray("items").length());
        assertEquals("Alice | See you at seven, I will bring the tickets",
                r.getJSONArray("items").getJSONObject(0).getString("text"));

        // A long message filling most of the list is still one row, even with 3+ labels.
        Node tall = view(p, "androidx.recyclerview.widget.RecyclerView", 0, 40, 320, 470).scroll();
        tall.add(view(p, "LinearLayout", 0, 40, 320, 440).add(
                view(p, "TextView", 10, 40, 300, 70).text("Bob"),
                view(p, "TextView", 10, 70, 300, 400).text("A very long message"),
                view(p, "TextView", 10, 400, 300, 430).text("10:15 AM")));
        a.clear().app("Chat", view(p, "FrameLayout", 0, 0, 320, 470).add(tall));
        r = a.service.readList(new JSONObject("{\"max_scrolls\":0}"), deadline);
        assertEquals(r.toString(), 1, r.getJSONArray("items").length());
        assertEquals("Bob | A very long message | 10:15 AM",
                r.getJSONArray("items").getJSONObject(0).getString("text"));

        // The only child of the list holding three rows is a wrapper: three items.
        Node wrapped = view(p, "androidx.recyclerview.widget.RecyclerView", 0, 40, 320, 470).scroll();
        Node column = view(p, "LinearLayout", 0, 40, 320, 280);
        for (int i = 0; i < 3; i++) {
            int top = 40 + i * 80;
            column.add(view(p, "LinearLayout", 0, top, 320, top + 80).add(
                    view(p, "TextView", 10, top + 10, 300, top + 40).text("Chat " + i),
                    view(p, "TextView", 10, top + 40, 300, top + 70).text("Last message " + i)));
        }
        wrapped.add(column);
        a.clear().app("Chat", view(p, "FrameLayout", 0, 0, 320, 470).add(wrapped));
        r = a.service.readList(new JSONObject("{\"max_scrolls\":0}"), deadline);
        assertEquals(r.toString(), 3, r.getJSONArray("items").length());
        assertEquals("Chat 2 | Last message 2", r.getJSONArray("items").getJSONObject(2).getString("text"));
    }

    @Test
    public void waitFiltersByEditableAndClickableConsistently() throws Exception {
        String p = SETTINGS;
        A11y a = new A11y();
        Node root = view(p, "FrameLayout", 0, 0, 320, 470).add(
                view(p, "TextView", 10, 20, 310, 60).text("Do you want to install this app?").id(p + ":id/message"),
                view(p, "LinearLayout", 10, 80, 200, 120).click().id(p + ":id/install_row").add(
                        view(p, "TextView", 20, 85, 190, 115).text("Install")),
                view(p, "EditText", 10, 140, 310, 180).edit().click().text("Query").id(p + ":id/search"));
        a.app("Settings", root);
        long deadline = android.os.SystemClock.uptimeMillis() + 20_000;

        // clickable:true ignores the non-clickable description and matches the clickable row label.
        JSONObject clickWait = a.service.waitFor(new JSONObject(
                "{\"text\":\"install\",\"clickable\":true,\"timeout_ms\":0,\"return_tree\":false}"), deadline);
        assertTrue(clickWait.toString(), clickWait.getBoolean("matched"));
        assertEquals("install_row", clickWait.getJSONObject("match").getString("res_id"));

        // clickable:false matches only the non-clickable description (not the clickable row).
        JSONObject nonClickWait = a.service.waitFor(new JSONObject(
                "{\"text\":\"install\",\"clickable\":false,\"timeout_ms\":0,\"return_tree\":false}"), deadline);
        assertTrue(nonClickWait.toString(), nonClickWait.getBoolean("matched"));
        assertEquals("message", nonClickWait.getJSONObject("match").getString("res_id"));

        // clickable:false does not match when only a clickable control has the text.
        assertFalse(a.service.waitFor(new JSONObject(
                "{\"text\":\"Install\",\"exact\":true,\"clickable\":false,\"timeout_ms\":0,\"return_tree\":false}"),
                deadline).getBoolean("matched"));

        // editable:true matches EditText even with text alone (without hint/res_id/class).
        JSONObject editWait = a.service.waitFor(new JSONObject(
                "{\"text\":\"Query\",\"editable\":true,\"timeout_ms\":0,\"return_tree\":false}"), deadline);
        assertTrue(editWait.toString(), editWait.getBoolean("matched"));
        assertEquals("search", editWait.getJSONObject("match").getString("res_id"));

        // Without editable, res_id matches the EditText; with editable:false it excludes the EditText.
        assertTrue(a.service.waitFor(new JSONObject(
                "{\"res_id\":\"search\",\"timeout_ms\":0,\"return_tree\":false}"), deadline).getBoolean("matched"));
        assertFalse(a.service.waitFor(new JSONObject(
                "{\"res_id\":\"search\",\"editable\":false,\"timeout_ms\":0,\"return_tree\":false}"),
                deadline).getBoolean("matched"));

        // text_gone is an independent whole-screen non-input check: even with editable:true,
        // Query inside EditText does not block text_gone:"Query", whereas non-input "Install" does.
        assertTrue(a.service.waitFor(new JSONObject(
                "{\"text_gone\":\"Query\",\"editable\":true,\"timeout_ms\":0,\"return_tree\":false}"),
                deadline).getBoolean("matched"));
        assertFalse(a.service.waitFor(new JSONObject(
                "{\"text_gone\":\"Install\",\"editable\":true,\"timeout_ms\":0,\"return_tree\":false}"),
                deadline).getBoolean("matched"));

        // Invalid null/non-boolean editable/clickable rejected.
        for (String bad : new String[] {
                "{\"text\":\"Install\",\"editable\":null,\"timeout_ms\":0}",
                "{\"text\":\"Install\",\"clickable\":\"true\",\"timeout_ms\":0}",
                "{\"editable\":1,\"timeout_ms\":0}"
        }) {
            try {
                a.service.waitFor(new JSONObject(bad), deadline);
                fail("waitFor should reject " + bad);
            } catch (BridgeException e) {
                assertEquals(bad, "invalid_args", e.code);
            }
        }
    }

    /** A chat bubble is a button with its message in it: a script reads all of it as it reads a text. */
    @Test public void theWholeLabelOfAButtonCanBeRead() throws Exception {
        String body = "All of this message is needed, to its last word. ".repeat(60).trim();
        A11y a = new A11y();
        a.app("Page", view(WEB, "FrameLayout", 0, 0, 320, 470).add(view(WEB, "FrameLayout", 0, 0, 320, 400).click().id(WEB + ":id/message").add(
                view(WEB, "TextView", 0, 0, 320, 400).text(body))));
        JSONObject m = find(a, "{\"res_id\":\"message\",\"max_chars\":20000}").getJSONArray("matches").getJSONObject(0);
        assertEquals(body, m.getString("label"));
        m = find(a, "{\"res_id\":\"message\",\"max_chars\":1000,\"offset\":500}").getJSONArray("matches").getJSONObject(0);
        assertEquals(body.substring(500, 1500).trim(), m.getString("label").trim());
        assertEquals(m.toString(), body.length(), m.getInt("label_length"));
        m = find(a, "{\"res_id\":\"message\"}").getJSONArray("matches").getJSONObject(0);
        assertTrue("short unless it is asked for", m.getString("label").length() < 510);
        assertEquals(m.toString(), body.length(), m.getInt("label_length"));
    }

    /** "due 5" instead of "Name 5 | not paid | due 5" would be a wrong answer: no label at all, and truncated. */
    @Test public void aSlowAppGivesNoHalfLabel() throws Exception {
        for (int ms : new int[] {0, 130, 170}) {
            Node list = view(WEB, "FrameLayout", 0, 0, 320, 470);
            List<Slow> all = new ArrayList<>();
            for (int i = 0; i < 12; i++) {
                Node row = view(WEB, "LinearLayout", 0, i * 30, 320, i * 30 + 30).click().id(WEB + ":id/row");
                for (int k = 0; k < 3; k++) {
                    Slow s = new Slow(new String[] {"Name ", "not paid ", "due "}[k] + i, 0, FOREVER);
                    Node t = view(WEB, "TextView", k * 100, i * 30, k * 100 + 100, i * 30 + 30);
                    t.info.setText(s);
                    all.add(s);
                    row.add(t);
                }
                list.add(row);
            }
            A11y a = new A11y();
            a.app("Bills", list);
            find(a, "{\"class\":\"Nothing\"}");
            for (Slow s : all) s.ms = ms;
            JSONObject r = find(a, "{\"res_id\":\"row\"}");
            int without = 0;
            for (int i = 0; i < r.getJSONArray("matches").length(); i++) {
                JSONObject m = r.getJSONArray("matches").getJSONObject(i);
                if (m.has("label")) assertEquals("Name " + i + " | not paid " + i + " | due " + i, m.getString("label"));
                else without++;
            }
            assertEquals(ms + " " + r, ms > 0, without > 0);
            assertEquals(ms + " " + r, ms > 0, r.optBoolean("truncated"));
        }
    }

    /** The bar of the launcher is there all the time: it is not the home screen that was waited for. */
    @Test public void aWaitForAnAppBehindAnotherSaysHowToWaitForIt() throws Exception {
        String clock = "com.sec.android.app.clockpackage", home = "com.sec.android.app.launcher";
        A11y a = new A11y();
        a.window(AccessibilityWindowInfo.TYPE_SYSTEM, "", new Rect(40, 0, 280, 90), view(clock, "FrameLayout", 40, 0, 280, 90).add(
                view(clock, "Button", 50, 50, 150, 80).click().text("Dismiss")));
        a.app("Page", view(WEB, "FrameLayout", 0, 0, 320, 470));
        JSONObject r = waitNow(a, "{\"package\":\"" + clock + "\"}");
        assertFalse(r.toString(), r.getBoolean("matched"));
        String hint = r.getString("hint"), said = hint.substring(hint.indexOf('{'), hint.indexOf('}') + 1);
        assertTrue(said, waitNow(a, said).getBoolean("matched"));

        android.content.IntentFilter homes = new android.content.IntentFilter(android.content.Intent.ACTION_MAIN);
        homes.addCategory(android.content.Intent.CATEGORY_HOME);
        homes.addCategory(android.content.Intent.CATEGORY_DEFAULT);
        android.content.ComponentName main = new android.content.ComponentName(home, home + ".Main");
        shadowOf(TestApp.app().getPackageManager()).addActivityIfNotPresent(main);
        shadowOf(TestApp.app().getPackageManager()).addIntentFilterForActivity(main, homes);
        a = new A11y();
        a.window(AccessibilityWindowInfo.TYPE_SYSTEM, "Taskbar", new Rect(0, 440, 320, 470), view(home, "FrameLayout", 0, 440, 320, 470).add(
                view(home, "TextView", 50, 440, 90, 470).click().desc("Apps")));
        a.app("Page", view(WEB, "FrameLayout", 0, 0, 320, 470));
        r = waitNow(a, "{\"package\":\"" + home + "\"}");
        assertFalse(r.toString(), r.getBoolean("matched"));
        assertFalse(r.toString(), r.optString("hint").contains("as window"));
    }

    /** A script takes an empty text for one that ends there, unless something says that it was not read. */
    @Test public void aLabelThatTimeRanOutForIsSaidToBeMissing() throws Exception {
        Node row = view(WEB, "LinearLayout", 0, 0, 320, 400).click().id(WEB + ":id/message");
        List<Slow> all = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            Slow s = new Slow("Paragraph " + i, 0, FOREVER);
            Node t = view(WEB, "TextView", 0, i * 60, 320, i * 60 + 60);
            t.info.setText(s);
            all.add(s);
            row.add(t);
        }
        A11y a = new A11y();
        a.app("Chat", view(WEB, "FrameLayout", 0, 0, 320, 470).add(row));
        find(a, "{\"class\":\"Nothing\"}");
        for (Slow s : all) s.ms = 250;
        JSONObject r = find(a, "{\"res_id\":\"message\",\"max_chars\":1000,\"offset\":0}");
        JSONObject m = r.getJSONArray("matches").getJSONObject(0);
        assertFalse(r.toString(), m.has("label"));
        assertTrue(r.toString(), r.getBoolean("truncated"));
        assertTrue(r.toString(), m.optBoolean("app_slow"));
    }
}
