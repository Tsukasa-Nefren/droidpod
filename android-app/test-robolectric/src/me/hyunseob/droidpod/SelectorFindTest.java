package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.robolectric.Shadows.shadowOf;

import android.view.accessibility.AccessibilityNodeInfo;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.util.ReflectionHelpers;

/**
 * Compound selectors (click / type target), the read-only find action and
 * one screen of read_list, on screens built of fake accessibility nodes.
 */
@RunWith(RobolectricTestRunner.class)
public class SelectorFindTest {
    private static final String SHOP = "com.example.shop";

    @Before
    public void freshInstall() {
        TestApp.reset();
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, "com.x8bit.bitwarden").commit();
        A11y.reset();
        // The service waits for a screen that changed in the last 150ms to settle;
        // Robolectric's clock only moves when told to, so start well past boot.
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(5));
    }

    private static Node view(String cls, int l, int t, int r, int b) {
        return Node.of(SHOP, "android.widget." + cls, l, t, r, b);
    }

    /** A cart: two sections with the same "Remove" buttons, a total line and a coupon field. */
    private static Node cart() {
        Node list = view("RecyclerView", 0, 40, 320, 400).scroll().id(SHOP + ":id/cart_list");
        list.add(
                view("TextView", 0, 40, 320, 60).text("Today").id(SHOP + ":id/date_header"),
                view("LinearLayout", 0, 60, 320, 120).id(SHOP + ":id/row").add(
                        view("TextView", 10, 60, 200, 90).text("Coffee beans"),
                        view("TextView", 10, 90, 200, 120).text("12,000 won"),
                        view("Button", 220, 70, 310, 110).click().text("Remove")),
                view("LinearLayout", 0, 120, 320, 180).id(SHOP + ":id/row").add(
                        view("TextView", 10, 120, 200, 150).text("Filter paper"),
                        view("TextView", 10, 150, 200, 180).text("3,000 won"),
                        view("Button", 220, 130, 310, 170).click().text("Remove")),
                view("TextView", 0, 180, 320, 200).text("Yesterday").id(SHOP + ":id/date_header"),
                view("LinearLayout", 0, 200, 320, 260).id(SHOP + ":id/row").add(
                        view("TextView", 10, 200, 200, 230).text("Kettle"),
                        view("TextView", 10, 230, 200, 260).text("45,000 won"),
                        view("Button", 220, 210, 310, 250).click().text("Remove")));
        Node summary = view("LinearLayout", 0, 400, 320, 470).id(SHOP + ":id/summary").add(
                view("TextView", 10, 400, 200, 420).text("Total: 60,000 won").id(SHOP + ":id/total"),
                view("EditText", 10, 420, 200, 450).edit().click().hint("Coupon code").showingHint()
                        .id(SHOP + ":id/coupon"),
                view("Button", 220, 420, 310, 460).click().text("Checkout"));
        return view("FrameLayout", 0, 0, 320, 470).add(list, summary);
    }

    private static JSONObject find(A11y a, String params) throws Exception {
        return a.service.find(new JSONObject(params));
    }

    /** resolveSelector, as click and type use it; returns the target's text or the error code. */
    private static String resolve(A11y a, String params, boolean editable) throws Exception {
        JSONObject p = new JSONObject(params);
        Selector sel = PhoneAccessibilityService.selectorFrom(p);
        Method m = PhoneAccessibilityService.class.getDeclaredMethod(
                "resolveSelector", Selector.class, boolean.class, boolean.class, JSONObject.class);
        m.setAccessible(true);
        try {
            AccessibilityNodeInfo n = (AccessibilityNodeInfo) m.invoke(a.service, sel, false, editable, p);
            android.graphics.Rect r = new android.graphics.Rect();
            n.getBoundsInScreen(r);
            return n.getClassName() + "@" + r.top;
        } catch (InvocationTargetException e) {
            if (!(e.getCause() instanceof BridgeException)) throw e;
            return ((BridgeException) e.getCause()).code;
        }
    }

    @Test
    public void findMatchesInReadingOrderWithIds() throws Exception {
        A11y a = new A11y();
        a.app("Shop", cart());

        JSONObject r = find(a, "{\"text_regex\":\"[0-9,]+ won\"}");
        assertEquals(SHOP, r.getString("package"));
        assertEquals(4, r.getInt("count"));
        JSONArray m = r.getJSONArray("matches");
        assertEquals("12,000 won", m.getJSONObject(0).getString("text"));
        assertEquals("Total: 60,000 won", m.getJSONObject(3).getString("text"));
        assertTrue("matches carry ids from a fresh tree", m.getJSONObject(0).getInt("node_id") > 0);
        assertFalse(m.getJSONObject(0).getBoolean("clickable"));

        JSONObject one = find(a, "{\"text_regex\":\"[0-9,]+ won\",\"index\":2}");
        assertEquals(1, one.getJSONArray("matches").length());
        assertEquals("45,000 won", one.getJSONArray("matches").getJSONObject(0).getString("text"));

        JSONObject within = find(a, "{\"res_id\":\"total\",\"within\":\"#summary\"}");
        assertEquals(1, within.getInt("count"));
        JSONObject nothing = find(a, "{\"text\":\"Kettle\",\"within\":\"#summary\"}");
        assertEquals(0, nothing.getInt("count"));

        JSONObject hint = find(a, "{\"hint\":\"coupon\"}");
        assertEquals(1, hint.getInt("count"));
        assertTrue(hint.getJSONArray("matches").getJSONObject(0).getBoolean("editable"));
    }

    /** Soft hyphens, marks for the direction of writing and letters written in parts show nothing to who reads the label. */
    @Test
    public void aLabelIsFoundByWhatItLooksLike() throws Exception {
        String[][] labels = {{"Daten\u00adschutz\u00aderkl\u00e4rung", "Datenschutzerkl\u00e4rung"}, {"\u1107\u1169\u1100\u1169\u1109\u1165.pdf", "\ubcf4\uace0\uc11c.pdf"},
                {"Ru\u0308ckseite.pdf", "R\u00fcckseite.pdf"}, {"\u2068J\u00fcrgen\u2069 added you", "J\u00fcrgen added you"}};
        for (String[] l : labels) {
            A11y.reset();
            A11y a = new A11y();
            a.app("Shop", view("FrameLayout", 0, 0, 320, 470).add(view("LinearLayout", 0, 40, 320, 100).click().add(
                    view("TextView", 0, 40, 320, 70).text(l[0]), view("TextView", 0, 70, 320, 100).text("2 MB"))));
            JSONObject q = new JSONObject().put("text", l[1]);
            JSONObject match = find(a, q.toString()).getJSONArray("matches").getJSONObject(0);
            assertEquals("the answer has the text as it is", l[0], match.getString("text"));
            assertEquals("the row takes the click", "android.widget.LinearLayout@40", resolve(a, q.toString(), false));
            assertEquals(1, find(a, new JSONObject().put("text", l[1] + " | 2 MB").toString()).getInt("count"));
            long end = android.os.SystemClock.uptimeMillis() + 60_000;
            JSONObject gone = a.service.waitFor(new JSONObject().put("text_gone", l[1]).put("timeout_ms", 0).put("return_tree", false), end);
            assertFalse(l[1] + " is still there: " + gone, gone.optBoolean("matched"));
        }
    }

    /** A description is cut where a text is. */
    @Test
    public void findCutsADescriptionWhereItCutsAText() throws Exception {
        A11y a = new A11y();
        a.app("Shop", view("FrameLayout", 0, 0, 320, 470).add(
                view("ImageView", 0, 0, 320, 200).desc("d".repeat(400)).id(SHOP + ":id/whole"),
                view("ImageView", 0, 200, 320, 400).desc("d".repeat(600)).id(SHOP + ":id/cut")));
        JSONObject whole = first(a, "{\"res_id\":\"whole\"}");
        assertEquals("d".repeat(400), whole.getString("desc"));
        assertFalse(whole.toString(), whole.has("desc_length"));
        JSONObject cut = first(a, "{\"res_id\":\"cut\"}");
        assertEquals("d".repeat(500) + "…", cut.getString("desc"));
        assertEquals(600, cut.getInt("desc_length"));
    }

    /** A letter in one text view: cut unless asked for, whole or in parts, never past the usual filters. */
    @Test
    public void findReadsLongTextInFull() throws Exception {
        StringBuilder sb = new StringBuilder("Dear Anna,");
        for (int i = 0; i < 300; i++) sb.append(" sentence ").append(i).append(" of the letter \uD83D\uDE00.");
        String letter = sb.toString();
        A11y a = new A11y();
        a.app("Shop", view("FrameLayout", 0, 0, 320, 470).add(
                view("TextView", 0, 0, 320, 200).text(letter).id(SHOP + ":id/body"),
                view("TextView", 0, 200, 320, 240).text("Short").desc("Short text").id(SHOP + ":id/short"),
                view("EditText", 0, 240, 320, 280).edit().password().text("hunter2".repeat(100)).id(SHOP + ":id/secret")));

        JSONObject cut = first(a, "{\"res_id\":\"body\"}");
        assertTrue(cut.getString("text"), cut.getString("text").endsWith("…") && cut.getString("text").length() <= 501);
        assertEquals("the whole length is told with a cut text", letter.length(), cut.getInt("text_length"));
        JSONObject whole = first(a, "{\"res_id\":\"body\",\"max_chars\":20000}");
        assertEquals(letter, whole.getString("text"));
        assertFalse(whole.has("text_length"));
        StringBuilder parts = new StringBuilder();
        while (parts.length() < letter.length()) {
            JSONObject part = first(a, "{\"res_id\":\"body\",\"max_chars\":1000,\"offset\":" + parts.length() + "}");
            assertEquals(letter.length(), part.getInt("text_length"));
            assertFalse("a part is never empty before the end", part.getString("text").isEmpty());
            parts.append(part.getString("text"));
        }
        assertEquals("the parts join to the letter", letter, parts.toString());
        JSONObject past = first(a, "{\"res_id\":\"body\",\"offset\":100000}");
        assertEquals("", past.getString("text"));
        assertEquals(letter.length(), past.getInt("text_length"));
        JSONObject small = first(a, "{\"res_id\":\"short\"}");
        assertFalse(small.toString(), small.has("text_length") || small.has("desc_length"));
        JSONObject secret = first(a, "{\"res_id\":\"secret\",\"max_chars\":20000,\"offset\":0}");
        assertTrue(secret.toString(), secret.getString("text").isEmpty() && !secret.has("text_length"));
        String json = a.capture("{\"format\":\"json\"}");
        assertTrue(json, json.contains("\"text_length\": " + letter.length()) || json.contains("\"text_length\":" + letter.length()));

        for (String bad : new String[] {"\"max_chars\":0", "\"max_chars\":20001", "\"offset\":-1", "\"offset\":\"1\""}) {
            try {
                find(a, "{\"text\":\"Dear\"," + bad + "}");
                fail(bad);
            } catch (BridgeException e) {
                assertEquals(bad, "invalid_args", e.code);
            }
        }
    }

    /** Android counts the blank lines too that the text is shown without. */
    @Test
    public void aCutTextIsKnownByItsWholeLength() throws Exception {
        A11y a = new A11y();
        for (int blank : new int[] {0, 1, 7}) {
            for (int length : new int[] {10_000, 10_020}) {
                String text = "\n".repeat(blank) + "x".repeat(length - blank);
                a.clear().app("Shop", view("FrameLayout", 0, 0, 320, 470).add(
                        view("TextView", 0, 0, 320, 200).text(text).id(SHOP + ":id/body"),
                        view("EditText", 0, 240, 320, 280).edit().password().text(text).id(SHOP + ":id/secret")));
                JSONObject r = first(a, "{\"res_id\":\"body\"}");
                assertEquals(blank + " of " + length, length == 10_000, r.has("text_may_be_cut"));
                assertFalse("how long a password is stays a secret", first(a, "{\"res_id\":\"secret\"}").has("text_may_be_cut"));
            }
        }
    }

    /** A click by selector tells what it hit, and that the label was not the one asked for. */
    @Test
    public void clickNamesWhatItHit() throws Exception {
        A11y a = new A11y();
        Node delete = view("FrameLayout", 200, 0, 320, 40).click().text("delete").desc("Delete Mobile Phone").id(SHOP + ":id/delete");
        // The view is gone after the click; what it was is still told.
        shadowOf(delete.info).setOnPerformActionListener((action, args) -> {
            a.clear().app("Shop", view("FrameLayout", 0, 0, 320, 470));
            return true;
        });
        Node row = view("LinearLayout", 0, 40, 320, 80).click().add(view("TextView", 0, 40, 320, 80).text("Mobile data"));
        shadowOf(row.info).setOnPerformActionListener((action, args) -> true);
        Node root = view("FrameLayout", 0, 0, 320, 470).add(delete, row,
                view("Button", 0, 80, 320, 120).click().text("Save"));
        a.app("Shop", root);
        JSONObject r = a.service.click(new JSONObject("{\"text\":\"Mobile Phone\",\"return_tree\":false}"));
        assertEquals("{\"class\":\"FrameLayout\",\"text\":\"delete\",\"desc\":\"Delete Mobile Phone\",\"res_id\":\"delete\"}",
                r.getJSONObject("match").toString());
        assertFalse("only part of the label matched", r.getBoolean("exact"));

        // The label of a row is the text that matched inside it.
        a.clear().app("Shop", root);
        r = a.service.click(new JSONObject("{\"text\":\"Mobile data\",\"return_tree\":false}"));
        assertEquals("{\"class\":\"LinearLayout\",\"text\":\"Mobile data\"}", r.getJSONObject("match").toString());
        assertFalse("an exact match says nothing more: " + r, r.has("exact"));
        r = a.service.click(new JSONObject("{\"target\":{\"text\":\"Mobile\",\"index\":1},\"long_click\":false,\"return_tree\":false}"));
        assertEquals("Mobile data", r.getJSONObject("match").getString("text"));
        assertFalse(r.getBoolean("exact"));
    }

    @Test
    public void typingNamesTheFieldWithThatHint() throws Exception {
        A11y a = new A11y();
        Node phone = view("EditText", 0, 0, 320, 40).edit().hint("Phone").showingHint();
        a.app("Shop", view("FrameLayout", 0, 0, 320, 470).add(phone,
                view("EditText", 0, 40, 320, 80).edit().hint("Phone number").showingHint(),
                view("EditText", 0, 80, 320, 120).edit().hint("Note").showingHint(),
                view("EditText", 0, 120, 320, 160).edit().hint("Note").showingHint(),
                view("TextView", 0, 160, 320, 200).text("City")));
        String[][] cases = {{"phone", "use target {\"hint\":\"phone\"}"}, {"Note", null}, {"City", null}, {"Zip", null}};
        for (String[] c : cases) {
            try {
                a.service.typeText(new JSONObject().put("text", "x").put("target", new JSONObject().put("text", c[0])),
                        android.os.SystemClock.uptimeMillis() + 5000);
                fail(c[0]);
            } catch (BridgeException e) {
                assertEquals("no_match", e.code);
                assertEquals(BridgeException.NOT_SENT, e.outcome);
                assertEquals(e.getMessage(), c[1] != null, e.getMessage().contains("has this as its hint"));
                if (c[1] != null) assertTrue(e.getMessage(), e.getMessage().contains(c[1]));
                // Scrolling is no use when the field is on screen.
                assertEquals(c[1] != null, e.toJson(true).has("hint"));
            }
        }
    }

    /** A date field of a web page is a Spinner that opens a picker. */
    @Test
    public void typingSaysThatAControlIsNoTextField() throws Exception {
        A11y a = new A11y();
        a.app("Shop", view("FrameLayout", 0, 0, 320, 470).add(
                view("EditText", 0, 0, 320, 40).edit().hint("Delivery").showingHint(),
                view("Spinner", 0, 40, 320, 80).id("day").text("Day").click(),
                view("Button", 0, 80, 320, 120).text("Delivery").click(),
                view("TextView", 0, 120, 320, 160).id("note").text("Day of delivery"),
                view("Button", 0, 160, 320, 200).text("Send message").click(),
                view("EditText", 0, 200, 320, 240).id("total").text("42").click(),
                view("EditText", 0, 240, 320, 280).id("code").text("7").click().disable()));
        String[][] cases = {
            {"{\"res_id\":\"total\"}", "not_editable", "matches a read-only field: it takes no text."},
            {"{\"res_id\":\"code\"}", "not_editable", "matches a disabled field: it takes no text now."},
            {"{\"res_id\":\"day\"}", "not_editable", "res_id \"day\" matches a Spinner, not a text field."},
            {"{\"text\":\"Day\"}", "not_editable", "text \"Day\" matches a Spinner, not a text field."},
            {"{\"text\":\"Delivery\"}", "no_match", "use target {\"hint\":\"Delivery\"}"},
            {"{\"res_id\":\"note\"}", "no_match", "no input field"},
            {"{\"res_id\":\"day\",\"editable\":true}", "no_match", "no input field"},
            // Only a part of what a button says: nobody named that button.
            {"{\"text\":\"Message\"}", "no_match", "no input field"},
        };
        for (String[] c : cases) {
            try {
                a.service.typeText(new JSONObject().put("text", "2027-01-29").put("target", new JSONObject(c[0])),
                        android.os.SystemClock.uptimeMillis() + 5000);
                fail(c[0]);
            } catch (BridgeException e) {
                assertEquals(c[0], c[1], e.code);
                assertEquals(BridgeException.NOT_SENT, e.outcome);
                assertTrue(e.getMessage(), e.getMessage().contains(c[2]));
                assertTrue("the screen shows what to click", e.attachScreen);
                String hint = e.toJson(true).optString("hint");
                if (c[0].contains("total")) assertTrue(hint, hint.startsWith("Click it"));
                if (c[0].contains("code")) assertTrue(hint, hint.startsWith("Look for"));
            }
        }
    }

    private static JSONObject first(A11y a, String params) throws Exception {
        return find(a, params).getJSONArray("matches").getJSONObject(0);
    }

    @Test
    public void protectedTextNeverMatches() throws Exception {
        // A protected app's notification text, shown by the system UI, is never matched.
        Set<String> hidden = new HashSet<>();
        GuardText.add(hidden, "Your code is 493817");
        ReflectionHelpers.setStaticField(NotificationBridgeService.class, "protectedTexts", GuardText.freeze(hidden));
        TestApp.prefs().edit().putBoolean(Prefs.KEY_SENSITIVE_GUARD, true).commit();
        String ui = "com.android.systemui";
        A11y a = new A11y();
        a.app("Notification shade", Node.of(ui, "android.widget.FrameLayout", 0, 0, 320, 470).add(
                Node.of(ui, "android.widget.FrameLayout", 0, 0, 320, 60).click().add(
                        Node.of(ui, "android.widget.TextView", 0, 0, 320, 30).text("Your code is 493817")),
                Node.of(ui, "android.widget.FrameLayout", 0, 60, 320, 120).click().add(
                        Node.of(ui, "android.widget.TextView", 0, 60, 320, 90).text("Your order shipped"))));
        assertEquals(1, find(a, "{\"text\":\"your\"}").getInt("count"));
        assertEquals(0, find(a, "{\"text_regex\":\"[0-9]{6}\"}").getInt("count"));
        assertEquals("no_match", resolve(a, "{\"text\":\"Your code is 493817\"}", false));
        assertEquals("android.widget.FrameLayout@60", resolve(a, "{\"text\":\"shipped\"}", false));

        // The name of a group and what a button shows on a long press are texts like the others.
        a.clear().app("Notification shade", Node.of(ui, "android.widget.FrameLayout", 0, 0, 320, 470).add(
                Node.of(ui, "android.widget.ListView", 0, 0, 320, 60).title("Your code is 493817"),
                Node.of(ui, "android.widget.ImageButton", 0, 60, 320, 120).click().tooltip("Your code is 493817"),
                Node.of(ui, "android.widget.ListView", 0, 120, 320, 180).title("Your orders")));
        String seen = a.capture("{}") + find(a, "{\"class\":\"ListView\"}") + find(a, "{\"text\":\"your\"}");
        assertFalse(seen, seen.contains("493817"));
        assertTrue(seen, seen.contains("Your orders"));
        assertEquals("no_match", resolve(a, "{\"text\":\"493817\"}", false));
        try {
            a.service.guardPixels();
            fail("a picture could show it");
        } catch (BridgeException e) {
            assertEquals("blocked_notification", e.code);
        }
        String own = BridgeService.PACKAGE;
        Prefs.saveWebhook(TestApp.app(), "https://hooks.example.com/droidpod?token=t0k3n", "s3cr3t-s3cr3t", "");
        a.clear().app("DroidPod", Node.of(own, "android.widget.FrameLayout", 0, 0, 320, 470).add(
                Node.of(own, "android.widget.ListView", 0, 0, 320, 60).title("Signed with s3cr3t-s3cr3t")));
        seen = a.capture("{}") + find(a, "{\"text\":\"Signed\"}");
        assertTrue(seen, seen.contains("Signed with"));
        assertFalse(seen, seen.contains("s3cr3t"));
    }

    @Test
    public void theNameOfAGroupFindsItAndWhatIsInIt() throws Exception {
        A11y a = new A11y();
        a.app("Shop", view("FrameLayout", 0, 0, 320, 470).add(
                view("ListView", 0, 0, 100, 200).click().scroll().title("Day").add(view("TextView", 0, 0, 100, 50).text("5")),
                view("ListView", 100, 0, 200, 200).click().scroll().title("Month").add(view("TextView", 100, 0, 200, 50).text("5"))));
        for (String key : new String[] {"text", "desc"}) {
            JSONObject m = find(a, "{\"" + key + "\":\"Month\"}");
            assertEquals(key, 1, m.getInt("count"));
            assertEquals("Month", m.getJSONArray("matches").getJSONObject(0).getString("text"));
        }
        assertEquals(1, find(a, "{\"text_regex\":\"^Mon\"}").getInt("count"));
        assertEquals("android.widget.TextView@0", resolve(a, "{\"text\":\"5\",\"within\":\"Month\"}", false));
        assertEquals("[100,0,200,50]", find(a, "{\"text\":\"5\",\"within\":{\"desc\":\"Month\"}}").getJSONArray("matches")
                .getJSONObject(0).getJSONArray("bounds").toString());
    }

    @Test
    public void compoundSelectorsResolveOneTarget() throws Exception {
        A11y a = new A11y();
        a.app("Shop", cart());

        assertEquals("three Remove buttons are never guessed between",
                "ambiguous_selector", resolve(a, "{\"text\":\"Remove\"}", false));
        assertEquals("index picks one in reading order",
                "android.widget.Button@130", resolve(a, "{\"text\":\"Remove\",\"index\":1}", false));
        assertEquals("index past the end", "no_match", resolve(a, "{\"text\":\"Remove\",\"index\":3}", false));
        assertEquals("a label resolves to its clickable button",
                "android.widget.Button@420", resolve(a, "{\"text\":\"checkout\"}", false));
        assertEquals("class narrows", "android.widget.Button@420",
                resolve(a, "{\"class\":\"Button\",\"within\":{\"res_id\":\"summary\"}}", false));
        assertEquals("desc does not look at text", "no_match", resolve(a, "{\"desc\":\"Checkout\"}", false));
        assertEquals("a within that matches nothing", "no_match",
                resolve(a, "{\"text\":\"Remove\",\"within\":\"#nowhere\"}", false));
        assertEquals("typing only targets input fields", "android.widget.EditText@420",
                resolve(a, "{\"hint\":\"Coupon\"}", true));
        assertEquals("a label is not a field", "no_match", resolve(a, "{\"text\":\"Total\"}", true));
        try {
            PhoneAccessibilityService.selectorFrom(new JSONObject("{\"text_regex\":\"([a-z\"}"));
            fail("a bad pattern must be refused");
        } catch (BridgeException e) {
            assertEquals("invalid_regex", e.code);
            assertEquals(BridgeException.NOT_SENT, e.outcome);
        }
        assertEquals(null, PhoneAccessibilityService.selectorFrom(new JSONObject("{\"index\":1,\"within\":\"#x\"}")));
    }

    @Test
    public void readListOneScreenWithGroups() throws Exception {
        A11y a = new A11y();
        a.app("Shop", cart());
        long deadline = android.os.SystemClock.uptimeMillis() + 45_000;
        JSONObject r = a.service.readList(new JSONObject(
                "{\"max_scrolls\":0,\"group_selector\":\"#date_header\"}"), deadline);
        assertEquals(BridgeException.NOT_SENT, r.getString("outcome"));
        assertEquals(0, r.getInt("scrolls"));
        assertEquals("max_scrolls", r.getString("stopped_by"));
        JSONArray items = r.getJSONArray("items");
        assertEquals(3, items.length());
        assertEquals("Coffee beans | 12,000 won | Remove", items.getJSONObject(0).getString("text"));
        assertEquals("Today", items.getJSONObject(0).getString("group"));
        assertEquals("Yesterday", items.getJSONObject(2).getString("group"));
        assertEquals("row", items.getJSONObject(2).getString("res_id"));
        assertEquals(SHOP, r.getString("package"));
        assertFalse(r.has("screen"));

        JSONObject stop = a.service.readList(new JSONObject(
                "{\"max_scrolls\":5,\"stop_on_text\":\"filter paper\"}"), deadline);
        assertEquals("stop_on_text", stop.getString("stopped_by"));
        // The whole screen the stop text was on is kept; with no group_selector the headers are rows too.
        assertEquals(5, stop.getJSONArray("items").length());

        JSONObject capped = a.service.readList(new JSONObject("{\"max_items\":2}"), deadline);
        assertEquals("max_items", capped.getString("stopped_by"));
        assertTrue(capped.getBoolean("truncated"));
        assertEquals(2, capped.getInt("count"));

        try {
            a.service.readList(new JSONObject("{\"stop_regex\":\"(\"}"), deadline);
            fail("a bad stop_regex must be refused");
        } catch (BridgeException e) {
            assertEquals("invalid_regex", e.code);
        }
        try {
            a.service.readList(new JSONObject("{\"direction\":\"left\"}"), deadline);
            fail("read_list only goes up or down");
        } catch (BridgeException e) {
            assertEquals("invalid_args", e.code);
        }
    }

    @Test
    public void readListRefusesProtectedApps() throws Exception {
        TestApp.prefs().edit().putBoolean(Prefs.KEY_SENSITIVE_GUARD, true).commit();
        ReflectionHelpers.setStaticField(PhoneAccessibilityService.class, "guardOn", true);
        A11y a = new A11y();
        String vault = "com.x8bit.bitwarden";
        a.app("Bitwarden", Node.of(vault, "android.widget.FrameLayout", 0, 0, 320, 470).add(
                Node.of(vault, "androidx.recyclerview.widget.RecyclerView", 0, 0, 320, 470).scroll().add(
                        Node.of(vault, "android.widget.TextView", 0, 0, 320, 40).text("bank login"))));
        try {
            a.service.readList(new JSONObject("{}"), android.os.SystemClock.uptimeMillis() + 45_000);
            fail("a protected app must not be read");
        } catch (BridgeException e) {
            assertEquals("blocked_app", e.code);
        }
        try {
            a.service.find(new JSONObject("{\"text\":\"bank\"}"));
            fail("find must not read a protected app");
        } catch (BridgeException e) {
            assertEquals("blocked_app", e.code);
        }
    }

    @Test
    public void strictValidationRejectsUnknownAndConflictingArgs() throws Exception {
        A11y a = new A11y();
        Node first = view("EditText", 10, 40, 200, 80).edit().focus().text("existing").id(SHOP + ":id/first");
        Node second = view("EditText", 10, 90, 200, 130).edit().hint("Second").id(SHOP + ":id/second");
        Node btn = view("Button", 10, 140, 200, 180).click().text("Submit").id(SHOP + ":id/submit");
        a.app("Shop", view("FrameLayout", 0, 0, 320, 470).add(first, second, btn));

        // getTree(format:"json") and find() both expose node_id.
        JSONObject tree = a.service.getTree(new JSONObject("{\"format\":\"json\"}"));
        JSONArray nodes = tree.getJSONObject("screen").getJSONArray("nodes");
        assertTrue(nodes.getJSONObject(0).has("node_id"));
        assertFalse(nodes.getJSONObject(0).has("id"));

        long deadline = android.os.SystemClock.uptimeMillis() + 5000;
        // phone_type must never fall through to focused field when selector keys are misplaced at top level.
        for (String bad : new String[] {
                "{\"text\":\"Hello\",\"res_id\":\"second\"}",
                "{\"text\":\"Hello\",\"hint\":\"Second\"}",
                "{\"text\":\"Hello\",\"node_id\":1001,\"target\":{\"res_id\":\"second\"}}",
                "{\"text\":\"Hello\",\"node_id\":\"1001\"}",
                "{\"text\":\"Hello\",\"target\":{\"hint\":\"Second\",\"resId\":\"second\"}}",
                "{\"text\":1234}"
        }) {
            try {
                a.service.typeText(new JSONObject(bad), deadline);
                fail("typeText should reject " + bad);
            } catch (BridgeException e) {
                assertEquals(bad, "invalid_args", e.code);
                assertEquals(bad, BridgeException.NOT_SENT, e.outcome);
                if (bad.contains("\"res_id\":\"second\"") || bad.contains("\"hint\":\"Second\",\"")) {
                    assertTrue(e.getMessage(), e.getMessage().contains("target"));
                }
            }
        }
        // Focused field text was untouched.
        assertEquals("existing", first.info.getText().toString());

        // click rejects conflicting modes and unknown keys.
        for (String bad : new String[] {
                "{\"node_id\":1001,\"text\":\"Submit\"}",
                "{\"node_id\":1001,\"x\":10,\"y\":20}",
                "{\"text\":\"Submit\",\"x\":10,\"y\":20}",
                "{\"text\":\"Submit\",\"coord_space\":\"screenshot\"}",
                "{\"within\":\"#box\"}",
                "{\"text\":\"Submit\",\"bogus\":true}"
        }) {
            try {
                a.service.click(new JSONObject(bad));
                fail("click should reject " + bad);
            } catch (BridgeException e) {
                assertEquals(bad, "invalid_args", e.code);
                assertEquals(bad, BridgeException.NOT_SENT, e.outcome);
            }
        }

        // scroll rejects mixing coordinate swipe and directional options.
        for (String bad : new String[] {
                "{\"x1\":10,\"y1\":20,\"x2\":30,\"y2\":40,\"direction\":\"down\"}",
                "{\"x1\":10,\"y1\":20,\"x2\":30,\"y2\":40,\"until_text\":\"End\"}",
                "{\"direction\":\"down\",\"duration_ms\":400}",
                "{\"direction\":\"down\",\"bogus\":1}"
        }) {
            try {
                a.service.scroll(new JSONObject(bad), deadline);
                fail("scroll should reject " + bad);
            } catch (BridgeException e) {
                assertEquals(bad, "invalid_args", e.code);
                assertEquals(bad, BridgeException.NOT_SENT, e.outcome);
            }
        }
    }

    @Test
    public void findCheckedAndReadFoldedVsFindOwnText() throws Exception {
        String p = "com.android.settings";
        Node root = Node.of(p, "android.widget.FrameLayout", 0, 0, 320, 470).add(
                Node.of(p, "android.widget.LinearLayout", 0, 40, 320, 100).click().id(p + ":id/row").add(
                        Node.of(p, "android.widget.TextView", 10, 45, 200, 70).text("Group share"),
                        Node.of(p, "android.widget.TextView", 10, 70, 200, 95).text("25.93MB"),
                        Node.of(p, "android.widget.CheckBox", 250, 50, 310, 90).click().check(true).id(p + ":id/checkbox")),
                Node.of(p, "android.widget.LinearLayout", 0, 100, 320, 160).click().disable().id(p + ":id/row2").add(
                        Node.of(p, "android.widget.TextView", 10, 105, 200, 130).text("Cache"),
                        Node.of(p, "android.widget.CheckBox", 250, 110, 310, 150).click().check(false).id(p + ":id/checkbox")));
        A11y a = new A11y();
        a.app("Settings", root);

        // read({format:"json"}) keeps folded row text and always emits boolean enabled.
        JSONObject screen = a.service.captureScreen(new JSONObject("{\"format\":\"json\"}"));
        JSONArray nodes = screen.getJSONArray("nodes");
        boolean foundFolded = false;
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.getJSONObject(i);
            assertTrue("read json node must have boolean enabled: " + n, n.get("enabled") instanceof Boolean);
            if ("row".equals(n.optString("res_id"))) {
                assertEquals("Group share | 25.93MB", n.getString("text"));
                assertTrue(n.getBoolean("enabled"));
                foundFolded = true;
            }
            if ("row2".equals(n.optString("res_id"))) {
                assertFalse(n.getBoolean("enabled"));
            }
        }
        assertTrue(foundFolded);

        // find() preserves each node's own unfolded text and includes checked only on checkable nodes.
        JSONObject rowFind = find(a, "{\"res_id\":\"row\"}");
        assertEquals(1, rowFind.getInt("count"));
        JSONObject rowMatch = rowFind.getJSONArray("matches").getJSONObject(0);
        assertEquals("", rowMatch.getString("text"));
        assertTrue(rowMatch.getBoolean("enabled"));
        assertTrue("a row says it of the only box in it", rowMatch.getBoolean("checked"));

        JSONObject cbFind = find(a, "{\"res_id\":\"checkbox\"}");
        assertEquals(2, cbFind.getInt("count"));
        JSONObject cb0 = cbFind.getJSONArray("matches").getJSONObject(0);
        JSONObject cb1 = cbFind.getJSONArray("matches").getJSONObject(1);
        assertTrue(cb0.has("checked") && cb0.getBoolean("checked"));
        assertTrue(cb1.has("checked") && !cb1.getBoolean("checked"));
    }

    @Test
    public void editableAndClickableFiltersMatchFindSemantics() throws Exception {
        // Search box ("Weather", editable+clickable) + clickable row holding non-clickable TextView("Weather")
        // + plain non-clickable description TextView("Weather info") + large root container (clickable, >50% screen).
        Node root = view("FrameLayout", 0, 0, 320, 470).click().add(
                view("AutoCompleteTextView", 10, 10, 310, 50).edit().click().text("Weather").id(SHOP + ":id/search"),
                view("LinearLayout", 0, 60, 320, 110).click().id(SHOP + ":id/result_row").add(
                        view("TextView", 10, 65, 200, 105).text("Weather")),
                view("TextView", 10, 120, 310, 150).text("Weather").id(SHOP + ":id/plain_label"),
                view("Button", 10, 170, 150, 210).click().text("Install").id(SHOP + ":id/install_btn"),
                view("TextView", 10, 220, 310, 260).text("Do you want to install?").id(SHOP + ":id/install_desc"));
        A11y a = new A11y();
        a.app("Shop", root);

        // find() effective clickable matches clickable filter consistently:
        // - search box: editable=true, clickable=true
        // - TextView inside result_row: editable=false, clickable=true (via clickable ancestor)
        // - plain_label under full-screen FrameLayout: editable=false, clickable=false (>50% ancestor does not count)
        JSONObject allWeather = find(a, "{\"text\":\"Weather\"}");
        assertEquals(3, allWeather.getInt("count"));
        JSONArray am = allWeather.getJSONArray("matches");
        assertTrue(am.getJSONObject(0).getBoolean("editable") && am.getJSONObject(0).getBoolean("clickable"));
        assertTrue(!am.getJSONObject(1).getBoolean("editable") && am.getJSONObject(1).getBoolean("clickable"));
        assertTrue(!am.getJSONObject(2).getBoolean("editable") && !am.getJSONObject(2).getBoolean("clickable"));

        // editable:false + clickable:true isolates the result row label (excluding EditText and plain_label).
        JSONObject rowOnly = find(a, "{\"text\":\"Weather\",\"editable\":false,\"clickable\":true}");
        assertEquals(1, rowOnly.getInt("count"));
        assertEquals("TextView", rowOnly.getJSONArray("matches").getJSONObject(0).getString("class"));
        assertTrue(rowOnly.getJSONArray("matches").getJSONObject(0).getBoolean("clickable"));
        assertFalse(rowOnly.getJSONArray("matches").getJSONObject(0).getBoolean("editable"));

        // clickable:false isolates plain_label (excluding clickable button/row and EditText).
        JSONObject nonClickable = find(a, "{\"text\":\"Weather\",\"clickable\":false}");
        assertEquals(1, nonClickable.getInt("count"));
        assertEquals("plain_label", nonClickable.getJSONArray("matches").getJSONObject(0).getString("res_id"));
        assertFalse(nonClickable.getJSONArray("matches").getJSONObject(0).getBoolean("clickable"));

        // editable:true alone finds the search field.
        JSONObject editOnly = find(a, "{\"editable\":true}");
        assertEquals(1, editOnly.getInt("count"));
        assertEquals("search", editOnly.getJSONArray("matches").getJSONObject(0).getString("res_id"));

        // resolveSelector for click resolves {"text":"Weather","editable":false} to result_row (skipping search box).
        assertEquals("android.widget.LinearLayout@60",
                resolve(a, "{\"text\":\"Weather\",\"editable\":false}", false));
        // Without editable:false, both search box and result_row are clickable -> ambiguous_selector.
        assertEquals("ambiguous_selector",
                resolve(a, "{\"text\":\"Weather\"}", false));
        // clickable:false resolves to the plain label itself.
        assertEquals("android.widget.TextView@120",
                resolve(a, "{\"text\":\"Weather\",\"clickable\":false}", false));
        // clickable:true on "Install" skips the description TextView and resolves to the Button.
        assertEquals("android.widget.Button@170",
                resolve(a, "{\"text\":\"install\",\"clickable\":true}", false));
    }

    @Test
    public void clickTargetAliasWorksAndRejectsMixing() throws Exception {
        Node root = view("FrameLayout", 0, 0, 320, 470).add(
                view("AutoCompleteTextView", 10, 10, 310, 50).edit().click().text("Weather").id(SHOP + ":id/search"),
                view("LinearLayout", 0, 60, 320, 110).click().id(SHOP + ":id/result_row").add(
                        view("TextView", 10, 65, 200, 105).text("Weather")),
                view("Button", 10, 170, 150, 210).click().text("Submit").id(SHOP + ":id/submit"));
        A11y a = new A11y();
        a.app("Shop", root);

        // target object alias (compatible with phone_type.target) works with boolean filters.
        JSONObject clicked = a.service.click(new JSONObject(
                "{\"target\":{\"text\":\"Weather\",\"editable\":false,\"clickable\":true},\"return_tree\":false}"));
        assertEquals(BridgeException.SENT, clicked.getString("outcome"));

        // target string shorthand works too.
        JSONObject clickedStr = a.service.click(new JSONObject("{\"target\":\"Submit\",\"return_tree\":false}"));
        assertEquals(BridgeException.SENT, clickedStr.getString("outcome"));

        // Top-level selector format still works unchanged.
        JSONObject clickedTop = a.service.click(new JSONObject("{\"text\":\"Submit\",\"return_tree\":false}"));
        assertEquals(BridgeException.SENT, clickedTop.getString("outcome"));

        // Mixing target with top-level selector keys, node_id, coords, or invalid target is rejected.
        for (String bad : new String[] {
                "{\"target\":{\"text\":\"Submit\"},\"text\":\"Submit\"}",
                "{\"target\":{\"text\":\"Submit\"},\"within\":\"#result_row\"}",
                "{\"target\":{\"text\":\"Submit\"},\"index\":0}",
                "{\"target\":{\"text\":\"Submit\"},\"editable\":false}",
                "{\"target\":{\"text\":\"Submit\"},\"clickable\":true}",
                "{\"target\":{\"text\":\"Submit\"},\"node_id\":1001}",
                "{\"target\":{\"text\":\"Submit\"},\"x\":10,\"y\":20}",
                "{\"target\":{\"text\":\"Submit\"},\"coord_space\":\"screenshot\"}",
                "{\"target\":\"Submit\",\"text\":\"Submit\"}",
                "{\"target\":null}",
                "{\"target\":{}}",
                "{\"target\":{\"within\":\"#result_row\"}}",
                "{\"target\":\"   \"}",
                "{\"target\":123}",
                "{\"target\":{\"text\":\"Submit\",\"long_click\":true}}",
                "{\"node_id\":1001,\"clickable\":true}",
                "{\"text\":\"Submit\",\"editable\":null}",
                "{\"text\":\"Submit\",\"clickable\":\"true\"}"
        }) {
            try {
                a.service.click(new JSONObject(bad));
                fail("click should reject " + bad);
            } catch (BridgeException e) {
                assertEquals(bad, "invalid_args", e.code);
                assertEquals(bad, BridgeException.NOT_SENT, e.outcome);
            }
        }

        // phone_type hints target when top-level editable/clickable is passed,
        // and rejects impossible target.editable:false early as invalid_args.
        long deadline = android.os.SystemClock.uptimeMillis() + 5000;
        for (String bad : new String[] {
                "{\"text\":\"hi\",\"editable\":true}",
                "{\"text\":\"hi\",\"clickable\":true}",
                "{\"text\":\"hi\",\"target\":{\"text\":\"Weather\",\"editable\":false}}"
        }) {
            try {
                a.service.typeText(new JSONObject(bad), deadline);
                fail("typeText should reject " + bad);
            } catch (BridgeException e) {
                assertEquals(bad, "invalid_args", e.code);
                assertTrue(e.getMessage(), e.getMessage().contains("target"));
            }
        }
    }

    @Test
    public void broadBooleanWithinPrunesNestedScopes() throws Exception {
        Node root = view("FrameLayout", 0, 0, 320, 470);
        Node cur = root;
        for (int i = 0; i < 25; i++) {
            Node next = view("LinearLayout", 0, 0, 320, 470).id(SHOP + ":id/wrap_" + i);
            cur.add(next);
            cur = next;
        }
        Node submit = view("Button", 10, 100, 150, 140).click().text("Submit").id(SHOP + ":id/submit");
        cur.add(submit);
        A11y a = new A11y();
        a.app("Shop", root);

        JSONObject found = find(a, "{\"text\":\"Submit\",\"within\":{\"editable\":false}}");
        assertEquals(1, found.getInt("count"));
        assertEquals("submit", found.getJSONArray("matches").getJSONObject(0).getString("res_id"));

        // Verify pruneNestedScopes collapses all nested descendants down to the single outermost scope.
        Method prune = PhoneAccessibilityService.class.getDeclaredMethod("pruneNestedScopes", java.util.List.class);
        prune.setAccessible(true);
        java.util.List<AccessibilityNodeInfo> all = new java.util.ArrayList<>();
        AccessibilityNodeInfo walk = a.service.getRootInActiveWindow();
        while (walk != null) {
            all.add(walk);
            walk = walk.getChildCount() > 0 ? walk.getChild(0) : null;
        }
        @SuppressWarnings("unchecked")
        java.util.List<AccessibilityNodeInfo> pruned = (java.util.List<AccessibilityNodeInfo>) prune.invoke(null, all);
        assertEquals("27 nested scopes collapse to 1 root scope", 1, pruned.size());
    }

    /** Scrolled to or waited for, a row that is open already says so before the tap that would close it. */
    @Test
    public void aMatchSaysWhatAClickWouldTurnAround() throws Exception {
        A11y a = new A11y();
        Node list = view("RecyclerView", 0, 0, 320, 470).scroll();
        Node wifi = view("Switch", 0, 0, 320, 40).click().check(true).text("Wi-Fi");
        list.add(wifi,
                view("LinearLayout", 0, 40, 320, 80).click().newer("EXPANDED_STATE", 3).add(view("TextView", 0, 40, 200, 80).text("Order 7")),
                view("TextView", 0, 80, 320, 120).text("Plain"),
                view("Switch", 0, 120, 320, 160).click().check(true).text("Sound"),
                view("Switch", 0, 160, 320, 200).click().check(false).text("Sound"));
        shadowOf(wifi.info).setOnPerformActionListener((action, args) -> true);
        a.app("Settings", view("FrameLayout", 0, 0, 320, 470).add(list));
        long end = android.os.SystemClock.uptimeMillis() + 60_000;
        for (boolean scroll : new boolean[] {true, false}) {
            for (String[] t : new String[][] {{"Wi-Fi", null, "true"}, {"Order 7", "expanded", null}, {"Plain", null, null}}) {
                JSONObject m = (scroll ? a.service.scroll(new JSONObject().put("until_text", t[0]), end)
                        : a.service.waitFor(new JSONObject().put("text", t[0]), end)).getJSONObject("match");
                assertEquals(m.toString(), t[1], m.has("state") ? m.getString("state") : null);
                assertEquals(m.toString(), t[2], m.has("checked") ? String.valueOf(m.getBoolean("checked")) : null);
            }
        }
        try {
            fail(a.service.click(new JSONObject("{\"text\":\"Sound\"}")).toString());
        } catch (BridgeException e) {
            JSONArray both = e.extra.getJSONArray("candidates");
            assertTrue(both.toString(), both.getJSONObject(0).getBoolean("checked") && !both.getJSONObject(1).getBoolean("checked"));
        }
        // That one is of before the click, beside a tree of after it.
        JSONObject m = a.service.click(new JSONObject("{\"text\":\"Wi-Fi\",\"settle\":\"none\"}")).getJSONObject("match");
        assertFalse(m.toString(), m.has("checked"));
    }

    private static String checked(JSONObject match) throws Exception {
        return match.has("checked") ? String.valueOf(match.getBoolean("checked")) : null;
    }

    /** Settings: the radio button or switch stands beside the label, and only the two together say what is chosen. */
    @Test
    public void aLabelSaysWhetherItsRowIsChosen() throws Exception {
        Node hidden = view("CheckBox", 280, 200, 310, 230).check(true).invisible();
        Node five = view("LinearLayout", 0, 40, 320, 80).click().add(
                view("FrameLayout", 0, 40, 60, 80).add(view("RadioButton", 10, 45, 40, 75).check(true)), view("TextView", 60, 45, 200, 75).text("5 minutes"));
        Node list = view("RecyclerView", 0, 0, 320, 240).scroll().add(
                view("LinearLayout", 0, 0, 320, 40).click().add(
                        view("RadioButton", 10, 5, 40, 35).check(false), view("TextView", 60, 5, 200, 35).text("1 minute")),
                five,
                // Which of the two is meant nobody can tell.
                view("LinearLayout", 0, 80, 320, 120).click().add(view("CheckBox", 10, 85, 40, 115).check(true),
                        view("TextView", 60, 85, 200, 115).text("Two boxes"), view("Switch", 280, 85, 310, 115).click().check(true)),
                view("LinearLayout", 0, 120, 320, 160).click().add(view("TextView", 60, 125, 200, 155).text("No box")),
                view("LinearLayout", 0, 160, 320, 200).click().add(
                        view("CheckBox", 10, 165, 40, 195).newer("CHECKED", 2).check(false), view("TextView", 60, 165, 200, 195).text("Partly")),
                view("LinearLayout", 0, 200, 320, 240).click().add(hidden, view("TextView", 60, 205, 200, 235).text("Unseen box")));
        // Not a row: a list that takes a click, and a page. Nor is a label with no row at all in one.
        Node pane = view("ListView", 0, 240, 320, 290).scroll().click().add(
                view("CheckBox", 10, 245, 40, 285).check(true), view("TextView", 60, 245, 200, 285).text("In a list"));
        Node plain = view("LinearLayout", 0, 290, 320, 330).add(
                view("CheckBox", 10, 295, 40, 325).check(true), view("TextView", 60, 295, 200, 325).text("In no row"));
        A11y a = new A11y();
        a.app("Settings", view("FrameLayout", 0, 0, 320, 470).add(list, pane, plain));
        long end = android.os.SystemClock.uptimeMillis() + 60_000;
        for (String[] t : new String[][] {{"1 minute", "false"}, {"5 minutes", "true"}, {"Two boxes", null}, {"No box", null},
                {"Partly", null}, {"Unseen box", null}, {"In a list", null}, {"In no row", null}}) {
            JSONObject q = new JSONObject().put("text", t[0]);
            assertEquals(t[0], t[1], checked(find(a, q.toString()).getJSONArray("matches").getJSONObject(0)));
            assertEquals(t[0], t[1], checked(a.service.waitFor(q, end).getJSONObject("match")));
            assertEquals(t[0], t[1], checked(a.service.scroll(new JSONObject().put("until_text", t[0]), end).getJSONObject("match")));
        }
        JSONArray all = find(a, "{\"text_regex\":\"minute\"}").getJSONArray("matches");
        assertEquals("false true", checked(all.getJSONObject(0)) + " " + checked(all.getJSONObject(1)));
        // The page as a whole takes clicks and has one box on it.
        A11y.reset();
        a = new A11y();
        a.app("Settings", view("FrameLayout", 0, 0, 320, 470).click().desc("Terms").add(view("CheckBox", 10, 5, 40, 35).check(true)));
        assertNull(checked(find(a, "{\"desc\":\"Terms\"}").getJSONArray("matches").getJSONObject(0)));
        assertNull(checked(a.service.waitFor(new JSONObject("{\"text\":\"Terms\"}"), end).getJSONObject("match")));
    }
}
