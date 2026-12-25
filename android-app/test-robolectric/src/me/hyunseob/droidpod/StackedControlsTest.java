package me.hyunseob.droidpod;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.os.SystemClock;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

/** Two controls in the same place, such as a selection toolbar over the normal one: a person sees the upper one. */
@RunWith(RobolectricTestRunner.class)
public class StackedControlsTest {
    private static final String PKG = "com.example.files";
    private A11y a;
    private RpcDispatcher rpc;
    private String clicked;

    @Before public void setup() {
        TestApp.reset();
        A11y.reset();
        a = new A11y();
        PhoneAccessibilityService.instance = a.service;
        rpc = new RpcDispatcher(a.service);
        clicked = null;
    }

    private Node more(String name, int top) {
        Node n = Node.of(PKG, "ImageButton", 260, top, 310, top + 40).desc("More options").click();
        shadowOf(n.info).setOnPerformActionListener((action, args) -> {
            clicked = name;
            return true;
        });
        return n;
    }

    private Node bar(int order, Node... kids) {
        Node bar = Node.of(PKG, "ViewGroup", 0, 0, 320, 50).add(kids);
        bar.info.setDrawingOrder(order);
        return bar;
    }

    private void screen(Node... kids) {
        a.clear().app("Files", Node.of(PKG, "FrameLayout", 0, 0, 320, 470).add(kids));
    }

    private JSONObject click(JSONObject p) throws Exception {
        return rpc.dispatch("click", p.put("desc", "More options").put("return_tree", false),
                SystemClock.uptimeMillis() + 5000, "test", 0);
    }

    @Test public void theOneDrawnOnTopIsMeant() throws Exception {
        screen(bar(1, more("normal", 5)), bar(2, more("selection", 5)));
        assertEquals("sent", click(new JSONObject()).getString("outcome"));
        assertEquals("selection", clicked);
        // Raised above a later sibling.
        screen(bar(2, more("raised", 5)), bar(1, more("later", 5)));
        assertEquals("sent", click(new JSONObject()).getString("outcome"));
        assertEquals("raised", clicked);
        // An index still counts every match.
        screen(bar(1, more("normal", 5)), bar(2, more("selection", 5)));
        assertEquals("sent", click(new JSONObject().put("index", 0)).getString("outcome"));
        assertEquals("normal", clicked);
    }

    @Test public void theAnswerNamesTheUpperOneToo() throws Exception {
        screen(bar(1, more("normal", 5)), bar(2, more("selection", 5)));
        JSONObject r = rpc.dispatch("click", new JSONObject().put("desc", "options").put("return_tree", false),
                SystemClock.uptimeMillis() + 5000, "test", 0);
        assertEquals("selection", clicked);
        assertEquals("More options", r.getJSONObject("match").getString("text"));
        assertFalse(r.getBoolean("exact"));
    }

    @Test public void withoutADrawingOrderItAsksAndTellsThemApart() throws Exception {
        screen(bar(0, more("normal", 5)), bar(0, more("selection", 5)));
        JSONObject res = click(new JSONObject());
        assertEquals("ambiguous_selector", res.getString("error_code"));
        assertNull(clicked);
        JSONArray c = res.getJSONArray("candidates");
        assertEquals(2, c.length());
        assertTrue(c.toString(), c.getJSONObject(0).getBoolean("maybe_covered"));
        assertFalse(c.toString(), c.getJSONObject(1).has("maybe_covered"));
    }

    @Test public void aThirdOneElsewhereKeepsTheRefusal() throws Exception {
        screen(bar(1, more("normal", 5)), bar(2, more("selection", 5)), bar(3, more("row", 200)));
        JSONObject res = click(new JSONObject());
        assertEquals("ambiguous_selector", res.getString("error_code"));
        JSONArray c = res.getJSONArray("candidates");
        assertEquals("the places match what index counts", 3, c.length());
        assertTrue(c.toString(), c.getJSONObject(0).getBoolean("covered"));
        assertFalse(c.toString(), c.getJSONObject(1).has("covered") || c.getJSONObject(2).has("covered"));
    }

    @Test public void aControlThatOnlyHoldsTheSameOneIsNoRival() throws Exception {
        screen(more("outer", 5).add(more("inner", 5)));
        assertEquals("sent", click(new JSONObject()).getString("outcome"));
        assertEquals("inner", clicked);
    }

    @Test public void twoControlsOneInTheOtherStayAmbiguous() throws Exception {
        // The outer one is much larger, holds more than the other or says something else: it is a control of its own.
        Node row = Node.of(PKG, "LinearLayout", 0, 0, 320, 60).desc("More options").click().add(more("inner", 5));
        Node two = Node.of(PKG, "LinearLayout", 260, 5, 310, 45).desc("More options").click()
                .add(more("inner", 5), Node.of(PKG, "TextView", 260, 5, 270, 10).text("New"));
        Node other = Node.of(PKG, "LinearLayout", 260, 5, 310, 45).desc("More options for a.txt").click().add(more("inner", 5));
        for (Node outer : new Node[] {row, two}) {
            screen(outer);
            JSONObject res = click(new JSONObject());
            assertEquals("ambiguous_selector", res.getString("error_code"));
            assertFalse(res.toString(), res.toString().contains("\"covered\""));
        }
        screen(other);
        JSONObject res = rpc.dispatch("click", new JSONObject().put("desc", "options").put("return_tree", false),
                SystemClock.uptimeMillis() + 5000, "test", 0);
        assertEquals("ambiguous_selector", res.getString("error_code"));
        assertNull(clicked);
    }
}
