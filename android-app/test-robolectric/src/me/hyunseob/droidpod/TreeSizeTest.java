package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityWindowInfo;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** How many lines a tree has when the call names no number, on the screens of a Fold6. */
@RunWith(RobolectricTestRunner.class)
@Config(qualifiers = "w1856dp-h2160dp-mdpi")
public class TreeSizeTest {
    private static final String SHOP = "com.example.shop";
    private static final int LINES = 230;
    private A11y a;

    @Before public void setup() {
        TestApp.reset();
        A11y.reset();
        a = new A11y();
        PhoneAccessibilityService.instance = a.service;
    }

    /** An app in place with more lines than any default. */
    private AccessibilityWindowInfo app(Rect place, boolean active) {
        Node root = Node.of(SHOP, "FrameLayout", place.left, place.top, place.right, place.bottom);
        for (int i = 0; i < LINES; i++) {
            root.add(Node.of(SHOP, "TextView", place.left, place.top + i * 9, place.right, place.top + i * 9 + 9).text("line " + i));
        }
        AccessibilityWindowInfo w = a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Shop", place, root);
        shadowOf(w).setActive(active);
        shadowOf(w).setFocused(active);
        if (active) shadowOf(a.service).setRootInActiveWindow(root.info);
        return w;
    }

    private void assertLines(int expected, String params) throws Exception {
        for (String format : new String[] {"compact", "json"}) {
            JSONObject screen = a.service.captureScreen(new JSONObject(params).put("format", format));
            assertEquals(screen.toString().substring(0, 300), expected, screen.getInt("node_count"));
            assertEquals(LINES - expected, screen.getInt("omitted"));
            assertTrue(screen.getBoolean("truncated"));
        }
    }

    @Test public void theWholeInnerScreenHasRoomForMore() throws Exception {
        int id = app(new Rect(0, 0, 1856, 2160), true).getId();
        assertLines(200, "{}");
        assertLines(120, "{\"window\":" + id + "}");
        assertLines(120, "{\"window\":\"full\"}");
        assertLines(50, "{\"max_nodes\":50}");
        assertLines(120, "{\"max_nodes\":120}");
    }

    @Test public void aHalfHasNot() throws Exception {
        app(new Rect(0, 0, 917, 2160), false);
        app(new Rect(939, 0, 1856, 2160), true);
        assertLines(120, "{}");
        assertLines(120, "{\"window\":\"left\"}");
    }

    private static Node web(String cls, int y, String text) {
        Node n = Node.of(SHOP, cls, 0, y, 1856, y + 20).text(text);
        n.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "listItem");
        return n;
    }

    /** What can be seen comes first: a list of a page lists what it hides as well, here in front of the page's text. */
    @Test public void whatAListHidesIsLeftOutFirst() throws Exception {
        for (int hidden : new int[] {60, PhoneAccessibilityService.MAX_VISIT + 50}) {
            Node root = Node.of(SHOP, "android.webkit.WebView", 0, 0, 1856, 2160), list = web("android.view.View", 0, "").scroll();
            for (int i = 0; i < hidden; i++) {
                Node row = web("Button", 0, "").click().add(web("TextView", 0, "hidden " + i), web("EditText", 0, "field " + i).edit());
                for (Node n : new Node[] {row, row.kids().get(0), row.kids().get(1)}) n.info.getExtras().putBoolean("AccessibilityNodeInfo.offscreen", true);
                list.add(row);
            }
            root.add(list);
            for (int i = 0; i < 40; i++) root.add(web("android.view.View", 100 + i * 20, "").add(web("TextView", 100 + i * 20, "seen " + i)));
            a.clear().app("Shop", root);
            JSONObject screen = a.service.captureScreen(new JSONObject("{\"max_nodes\":50}"));
            String tree = screen.getString("tree");
            for (int i = 0; i < 40; i++) assertTrue(hidden + tree, tree.contains("\"seen " + i + "\""));
            assertTrue(tree, tree.contains("offscreen"));
            assertEquals(50, screen.getInt("node_count"));
            assertTrue(screen.getInt("omitted") > 0 && screen.getBoolean("truncated"));
        }
    }

    @Test
    @Config(qualifiers = "w968dp-h2376dp-mdpi")
    public void theCoverScreenHasNot() throws Exception {
        app(new Rect(0, 0, 968, 2376), true);
        assertLines(120, "{}");
    }
}
