package me.hyunseob.droidpod;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.graphics.Rect;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowAccessibilityNodeInfo;
import org.robolectric.shadows.ShadowAccessibilityService;
import org.robolectric.shadows.ShadowSystemClock;

/** What gets a click, a long press or a drag when controls of one window overlap, and what is said when it changed nothing. */
@RunWith(RobolectricTestRunner.class)
public class TouchPointTest {
    private static final String PKG = "com.example.shop";
    private A11y a;
    private RpcDispatcher rpc;
    private String pressed;
    /** What a touch does to the screen. */
    private Runnable effect;

    @Before public void setup() {
        TestApp.reset();
        A11y.reset();
        a = new A11y();
        PhoneAccessibilityService.instance = a.service;
        rpc = new RpcDispatcher(a.service);
        pressed = null;
        effect = () -> { };
    }

    private static Node view(String cls, int l, int t, int r, int b) {
        return Node.of(PKG, cls, l, t, r, b);
    }

    /** An element of a web page as Chrome reports it. */
    private static Node web(String role, int l, int t, int r, int b) {
        Node n = view("android.view.View", l, t, r, b);
        n.info.getExtras().putCharSequence("AccessibilityNodeInfo.chromeRole", role);
        return n;
    }

    private Node control(Node n, String name) {
        n.click();
        shadowOf(n.info).setOnPerformActionListener((action, args) -> {
            if (action == AccessibilityNodeInfo.ACTION_CLICK) pressed = name;
            return true;
        });
        return n;
    }

    private static Node order(int order, Node n) {
        n.info.setDrawingOrder(order);
        return n;
    }

    private void screen(Node... kids) {
        a.clear().app("Shop", view("FrameLayout", 0, 0, 320, 470).add(kids));
        shadowOf(a.service).getGesturesDispatched().clear();
        pressed = null;
    }

    private void page(Node... kids) {
        screen(view("android.webkit.WebView", 0, 0, 320, 470).add(web("rootWebArea", 0, 0, 320, 470).add(kids)));
    }

    /** Runs a call and lets every gesture succeed. */
    private JSONObject run(String action, JSONObject p) throws Exception {
        if (!p.has("return_tree")) p.put("return_tree", false);
        // Not right after the call before: a click on a web page would wait for what that one did.
        ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(600));
        FutureTask<JSONObject> task = new FutureTask<>(() -> rpc.dispatch(action, p, SystemClock.uptimeMillis() + 5000, "test", 0));
        new Thread(task).start();
        List<ShadowAccessibilityService.GestureDispatch> list = shadowOf(a.service).getGesturesDispatched();
        long end = System.currentTimeMillis() + 5000;
        for (int seen = 0; !task.isDone() && System.currentTimeMillis() < end; Thread.sleep(2)) {
            // The wait for the screen to come to rest goes by the clock of the phone.
            if (p.getBoolean("return_tree")) ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(5));
            if (list.size() <= seen) continue;
            effect.run();
            list.get(seen).callback().onCompleted(list.get(seen++).description());
        }
        return task.get(5, TimeUnit.SECONDS);
    }

    private JSONObject click(Object... keys) throws Exception {
        JSONObject p = new JSONObject();
        for (int i = 0; i < keys.length; i += 2) p.put((String) keys[i], keys[i + 1]);
        return run("click", p);
    }

    private int idOf(String text) throws Exception {
        JSONObject r = rpc.dispatch("get_tree", new JSONObject().put("format", "json").put("only_interactive", false),
                SystemClock.uptimeMillis() + 5000, "test", 0);
        org.json.JSONArray nodes = r.getJSONObject("screen").getJSONArray("nodes");
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.getJSONObject(i);
            if (text.equals(n.optString("text")) || text.equals(n.optString("res_id"))) return n.getInt("node_id");
        }
        throw new AssertionError(text + " is not in " + nodes);
    }

    private void touched(JSONObject r, int x, int y) throws Exception {
        assertEquals(r.toString(), "sent", r.getString("outcome"));
        assertEquals(r.toString(), x + "," + y, r.getInt("x") + "," + r.getInt("y"));
        assertNull(pressed);
    }

    private void acted(JSONObject r, String name) throws Exception {
        assertEquals(r.toString(), "sent", r.getString("outcome"));
        assertEquals(r.toString(), "accessibility_action", r.getString("method"));
        assertEquals(name, pressed);
        assertEquals("no touch as well", 0, shadowOf(a.service).getGesturesDispatched().size());
        pressed = null;
    }

    // ---- lists that hear only a finger

    /** A row of the Files app: only its actions say that it takes a long press. */
    private Node file(String name, int left, int top, int right, int bottom, boolean takes) {
        Node row = view("CardView", left, top, right, bottom).click();
        row.info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK);
        shadowOf(row.info).setOnPerformActionListener((action, args) -> {
            if (takes) pressed = (action == AccessibilityNodeInfo.ACTION_LONG_CLICK ? "select " : "open ") + name;
            return takes;
        });
        return row.add(view("TextView", left + 5, top + 10, right - 5, top + 30).text(name));
    }

    @Test public void aRowThatOffersTheLongPressOnlyAsAnActionGetsThat() throws Exception {
        screen(view("RecyclerView", 0, 0, 320, 470).scroll().add(file("a.txt", 0, 40, 320, 100, true), file("b.txt", 0, 100, 320, 160, true)));
        String tree = rpc.dispatch("get_tree", new JSONObject(), SystemClock.uptimeMillis() + 5000, "test", 0).getJSONObject("screen").getString("tree");
        assertTrue(tree, tree.contains("CardView \"a.txt\" click long ["));
        acted(click("text", "a.txt", "long_click", true), "select a.txt");
        acted(click("node_id", idOf("a.txt"), "long_click", true), "select a.txt");
        JSONObject r = click("x", 100, "y", 115, "long_click", true);
        assertEquals(r.toString(), "100,115", r.getInt("x") + "," + r.getInt("y"));
        acted(r, "select b.txt");
        acted(click("text", "a.txt"), "open a.txt");
        // Neither does it hear a tap.
        acted(click("x", 100, "y", 115), "open b.txt");
    }

    @Test public void anOrdinaryLongPressAtAPointStaysATouch() throws Exception {
        // It takes the touch itself, does not offer the action, refuses it, is a page, or has a button there.
        Node plain = file("plain", 0, 0, 320, 50, true).longClick(), refuses = file("refuses", 0, 60, 320, 110, false);
        Node with = file("with", 0, 120, 320, 180, true).add(control(view("ImageButton", 260, 130, 310, 170), "menu").desc("More"));
        screen(plain, refuses, with, control(view("Button", 0, 200, 320, 250), "button").text("Go"));
        for (int[] at : new int[][] {{100, 40}, {100, 90}, {280, 150}, {100, 220}, {100, 400}}) {
            touched(click("x", at[0], "y", at[1], "long_click", true), at[0], at[1]);
            touched(click("x", at[0], "y", at[1]), at[0], at[1]);
        }
        shadowOf(a.service).getGesturesDispatched().clear();
        acted(click("x", 100, "y", 170, "long_click", true), "select with");
        // A row that is not clickable either may well watch where in it the finger is.
        Node cell = file("cell", 0, 0, 320, 60, true);
        cell.info.setClickable(false);
        screen(cell);
        acted(click("x", 100, "y", 40, "long_click", true), "select cell");
        touched(click("x", 100, "y", 40), 100, 40);
        screen(file("map", 0, 0, 320, 470, true));
        touched(click("x", 100, "y", 220, "long_click", true), 100, 220);
        // What is drawn over the row gets the touch.
        screen(order(1, file("under", 0, 0, 320, 200, true)), order(2, control(view("Button", 0, 50, 320, 100), "bar").text("Bar")));
        touched(click("x", 100, "y", 70, "long_click", true), 100, 70);
        screen(order(2, file("over", 0, 0, 320, 200, true)), order(1, control(view("Button", 0, 50, 320, 100), "bar").text("Bar")));
        acted(click("x", 100, "y", 70, "long_click", true), "select over");
    }

    /** A key of the keyboard offers the long press as an action too, but the action only opens its other letters and leaves them open. */
    @Test public void aKeyOfTheKeyboardIsPressedByTouch() throws Exception {
        Node key = Node.of("example.keyboard", "Key", 0, 320, 40, 370).desc("E");
        key.info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK);
        key.info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK);
        shadowOf(key.info).setOnPerformActionListener((action, args) -> {
            pressed = "key";
            return true;
        });
        a.clear();
        int keys = a.window(AccessibilityWindowInfo.TYPE_INPUT_METHOD, "Keyboard",
                new Rect(0, 300, 320, 470), Node.of("example.keyboard", "Keyboard", 0, 300, 320, 470).add(key)).getId();
        a.app("Shop", view("FrameLayout", 0, 0, 320, 470).add(control(view("Button", 0, 0, 320, 50), "button").text("Go")));
        shadowOf(a.service).getGesturesDispatched().clear();
        pressed = null;
        touched(click("x", 20, "y", 345, "long_click", true), 20, 345);
        JSONObject window = new JSONObject().put("id", keys);
        JSONObject tree = rpc.dispatch("get_tree", new JSONObject().put("format", "json").put("only_interactive", false).put("window", window),
                SystemClock.uptimeMillis() + 5000, "test", 0);
        org.json.JSONArray nodes = tree.getJSONObject("screen").getJSONArray("nodes");
        int id = -1;
        for (int i = 0; i < nodes.length(); i++) if ("E".equals(nodes.getJSONObject(i).optString("desc"))) id = nodes.getJSONObject(i).getInt("node_id");
        assertTrue(tree.toString(), id > 0);
        JSONObject r = click("node_id", id, "window", window, "long_click", true);
        assertEquals(r.toString(), "gesture_bounds_fallback", r.optString("method"));
        assertNull(pressed);
    }

    // ---- web pages

    /** A card with its own button in the middle: title at (100,60), button around (160,130). */
    private void card() {
        page(control(web("genericContainer", 10, 40, 310, 230), "card").id("card").add(
                web("staticText", 20, 50, 180, 70).text("Blue Kettle"),
                control(web("button", 100, 110, 220, 150), "cart").text("Add to cart")));
    }

    @Test public void aTitleInACardIsTouchedWhereItIs() throws Exception {
        card();
        JSONObject r = click("text", "Blue Kettle");
        touched(r, 100, 60);
        assertEquals("gesture_web", r.getString("method"));
        assertFalse(r.has("maybe_covered_by"));
        touched(click("text", "Blue Kettle", "double_click", true), 100, 60);
        touched(click("text", "Blue Kettle", "long_click", true), 100, 60);
        touched(click("text", "Add to cart"), 160, 130);
    }

    @Test public void aCardWithAButtonInItsMiddleGetsItsOwnClick() throws Exception {
        card();
        acted(click("node_id", idOf("card")), "card");
        // A double click cannot be an action: it goes to the larger free part, below the button.
        touched(click("node_id", idOf("card"), "double_click", true), 160, 190);
        JSONObject drag = run("drag", new JSONObject().put("from_node_id", idOf("card")).put("x2", 160).put("y2", 400).put("hold_ms", 0));
        assertEquals(drag.toString(), "160,190", drag.getInt("x1") + "," + drag.getInt("y1"));
    }

    /** Chrome gives no drawing order, so both controls at a point are reached by the action, whichever is on top. */
    @Test public void aLinkUnderAFixedBarAndTheButtonOfTheBar() throws Exception {
        for (boolean barFirst : new boolean[] {false, true}) {
            Node link = control(web("link", 0, 420, 320, 450), "link").text("Terms");
            Node buy = control(web("button", 0, 400, 320, 470), "buy").text("Buy now");
            if (barFirst) page(buy, link); else page(link, buy);
            acted(click("text", "Terms"), "link");
            acted(click("node_id", idOf("Terms")), "link");
            acted(click("text", "Buy now"), "buy");
        }
    }

    @Test public void theBackgroundOfABarTakesTouchesToo() throws Exception {
        Node link = control(web("link", 0, 420, 320, 450), "link").text("Terms");
        Node bar = web("genericContainer", 0, 400, 320, 470).id("bar").add(control(web("button", 240, 410, 310, 460), "buy").text("Buy"));
        page(link, bar);
        acted(click("text", "Terms"), "link");
        // A paragraph that lies there holds no control, and a group the link is in is not over it.
        page(web("paragraph", 0, 400, 320, 470).add(web("staticText", 0, 400, 100, 418).text("Words")),
                web("group", 0, 410, 320, 460).add(link, control(web("button", 0, 452, 50, 460), "more").text("More")));
        touched(click("text", "Terms"), 160, 435);
    }

    @Test public void aRefusedActionIsFollowedByTheTouch() throws Exception {
        Node link = web("link", 0, 420, 320, 450).text("Terms").click();
        shadowOf(link.info).setOnPerformActionListener((action, args) -> false);
        page(link, control(web("button", 0, 400, 320, 470), "buy").text("Buy now"));
        JSONObject r = click("text", "Terms");
        touched(r, 160, 435);
        assertEquals("Buy now", r.getJSONObject("maybe_covered_by").getString("text"));
    }

    @Test public void plainTextKeepsTheTouch() throws Exception {
        // A card whose link is stretched over it: the touch on the text is what opens it.
        page(web("staticText", 20, 50, 300, 90).text("Holiday offer"), control(web("link", 10, 40, 310, 200), "open").desc("Details"));
        JSONObject r = click("text", "Holiday offer");
        touched(r, 160, 70);
        assertEquals("Details", r.getJSONObject("maybe_covered_by").getString("desc"));
        assertFalse(click("desc", "Details").has("maybe_covered_by"));
        // A button over a part of it leaves the rest.
        page(web("staticText", 20, 50, 300, 90).text("Holiday offer"), control(web("button", 120, 45, 200, 95), "close").text("Close"));
        r = click("text", "Holiday offer");
        touched(r, 70, 70);
        assertFalse(r.has("maybe_covered_by"));
    }

    @Test public void whatIsNoOtherControlDoesNotCount() throws Exception {
        Node item = control(web("listItem", 10, 40, 310, 80), "item").id("item").add(
                control(web("link", 10, 40, 300, 80), "link").text("News"));
        // Larger than half the window: the page behind a control, not another control.
        Node backdrop = control(web("genericContainer", 0, 0, 320, 470), "backdrop");
        page(backdrop, item);
        touched(click("node_id", idOf("item")), 160, 60);
        touched(click("text", "News"), 155, 60);
        // The holders of a control are not beside it.
        page(control(web("genericContainer", 10, 40, 310, 200), "outer").add(control(web("button", 20, 50, 120, 90), "inner").text("Inner")));
        touched(click("text", "Inner"), 70, 70);
    }

    /** An advert or a question over the whole page comes after what it covers, and has the touches. */
    @Test public void whatIsLaidOverTheWholePageTakesTheTouches() throws Exception {
        Node send = control(web("button", 10, 40, 310, 80), "send").text("Confirm booking");
        Node words = web("staticText", 10, 100, 310, 120).text("Terms apply");
        page(send, words, control(web("genericContainer", 0, 20, 320, 470), "advert").id("advert"));
        acted(click("text", "Confirm booking"), "send");
        for (Object[] touch : new Object[][] {{"text", "Confirm booking", "long_click", true}, {"text", "Terms apply"}}) {
            JSONObject r = click(touch);
            assertEquals(r.toString(), "advert", r.getJSONObject("maybe_covered_by").getString("res_id"));
        }
        // The same in an app, where the drawing order would tell, and with a layer that takes no clicks.
        screen(view("Button", 10, 40, 310, 80).text("Confirm booking"), control(view("View", 0, 20, 320, 470), "advert"));
        touched(click("text", "Confirm booking"), 160, 60);
        page(send, web("genericContainer", 0, 20, 320, 470).add(control(web("button", 10, 400, 310, 460), "more").text("More")));
        touched(click("text", "Confirm booking"), 160, 60);
    }

    /** Of a text in a card nothing but the card can be clicked. */
    @Test public void aTextIsNoElement() throws Exception {
        page(control(web("genericContainer", 10, 40, 310, 200), "card").add(web("staticText", 20, 50, 300, 90).text("Holiday offer")),
                control(web("button", 20, 45, 300, 95), "close").text("Close"));
        acted(click("text", "Holiday offer"), "card");
        // The picture in a button is no more than the button.
        page(control(web("button", 10, 40, 310, 200), "buy").add(web("image", 20, 50, 300, 90).text("Basket")),
                control(web("button", 20, 45, 300, 95), "close").text("Close"));
        acted(click("text", "Basket"), "buy");
    }

    /** The window for a selected text lies over the page's own button for bold letters. */
    @Test public void theToolbarOfASelectionHidesNoButton() throws Exception {
        for (String over : new String[] {"toolbar", "dialog", "other app"}) {
            String pkg = over.equals("other app") ? "com.example.other" : PKG;
            AccessibilityWindowInfo w = a.clear().window(AccessibilityWindowInfo.TYPE_APPLICATION, "", new Rect(20, 90, 220, 150),
                    Node.of(pkg, "FrameLayout", 20, 90, 220, 150).add(Node.of(pkg, "Button", 20, 90, 120, 150).click().text("Copy")));
            shadowOf(w).setFocused(over.equals("dialog"));
            shadowOf(w).setActive(over.equals("dialog"));
            int id = a.app("Shop", view("FrameLayout", 0, 0, 320, 470).add(view("android.webkit.WebView", 0, 0, 320, 470).add(
                    web("rootWebArea", 0, 0, 320, 470).add(control(web("toggleButton", 40, 100, 80, 140), "bold").text("Bold"))))).getId();
            shadowOf(a.service).getGesturesDispatched().clear();
            pressed = null;
            JSONObject r = click("text", "Bold", "window", new JSONObject().put("id", id));
            if (over.equals("toolbar")) acted(r, "bold");
            else assertEquals(over + r, "obscured", r.optString("error_code"));
            assertNull(over, pressed);
        }
    }

    /** A calendar that a page opens over its form lies on the rows of the form; many only listen to touches. */
    @Test public void whatAPageOpensOverItselfIsTouched() throws Exception {
        for (boolean last : new boolean[] {true, false}) {
            Node next = control(web("gridCell", 150, 105, 170, 125), "next").text("\u00bb");
            next.info.setClickable(false);
            Node calendar = control(web("genericContainer", 20, 90, 180, 230), "calendar").add(next);
            Node form = web("form", 10, 20, 310, 470).add(web("genericContainer", 10, 100, 310, 140).add(
                    control(web("checkBox", 10, 110, 30, 130), "check").text("Default")));
            if (last) page(form, calendar); else page(calendar, form);
            JSONObject r = click("text", "\u00bb");
            // What comes first can only be on top when the page says so, and Android does not tell. The calendar listens, and
            // asks which part of it was clicked.
            if (last) touched(r, 160, 115); else acted(r, "next");
        }
        // A bar that comes first is on top of what scrolls below it, however little of that is left.
        for (int height : new int[] {60, 300}) {
            page(web("banner", 0, 20, 320, 80).add(control(web("button", 240, 30, 310, 70), "menu").text("Menu")),
                    web("genericContainer", 0, 30, 320, 30 + height).add(control(web("link", 0, 35, 200, 65), "link").text("Terms")));
            acted(click("text", "Terms"), "link");
        }
    }

    /** A list of choices comes before what it lies over. It closes when one of them gets the focus, which the click action does first. */
    @Test public void aChoiceIsTouched() throws Exception {
        for (int right : new int[] {200, 310}) {
            page(web("listBox", 10, 90, 310, 200).add(control(web("listBoxOption", 10, 100, 310, 140), "purple").text("Purple")),
                    web("genericContainer", 10, 100, right, 140).add(control(web("checkBox", 10, 110, 30, 130), "check").text("Clearable")));
            touched(click("text", "Purple"), 160, 120);
        }
        // A link below it can be on top as well, for all that Android tells: beside it, or not by touch.
        page(web("listBox", 10, 90, 310, 200).add(control(web("listBoxOption", 10, 100, 310, 140), "purple").text("Purple")),
                control(web("link", 10, 100, 210, 140), "link").text("Terms"));
        touched(click("text", "Purple"), 260, 120);
        page(web("listBox", 10, 90, 310, 200).add(control(web("listBoxOption", 10, 100, 310, 140), "purple").text("Purple")),
                control(web("link", 10, 100, 310, 140), "link").text("Terms"));
        acted(click("text", "Purple"), "purple");
    }

    private static Node offscreen(Node n) {
        n.info.getExtras().putBoolean("AccessibilityNodeInfo.offscreen", true);
        return n;
    }

    /** Chrome gives what a list of a page hides its place all the same, where the rest of the page is. */
    @Test public void whatAListOfThePageHidesIsNotTouched() throws Exception {
        for (Node list : new Node[] {web("list", 0, 100, 320, 300).scroll(), Node.of(PKG, "android.app.AlertDialog", 0, 100, 320, 300)}) {
            list.info.getExtras().putCharSequence("AccessibilityNodeInfo.chromeRole", "list");
            page(web("staticText", 0, 300, 320, 470).text("Footer"), list.add(
                    control(web("button", 0, 270, 100, 320), "cut").text("Half in"),
                    control(web("button", 100, 285, 200, 335), "edge").text("Only its edge"),
                    offscreen(control(web("button", 0, 340, 320, 390), "out").text("Out of it")),
                    control(web("button", 220, 400, 300, 440), "fixed").text("Fixed on the screen")));
            touched(click("text", "Half in"), 50, 285);
            shadowOf(a.service).getGesturesDispatched().clear();
            acted(click("text", "Only its edge"), "edge");
            acted(click("text", "Out of it"), "out");
            acted(click("node_id", idOf("Out of it")), "out");
            for (String text : new String[] {"Only its edge", "Out of it"}) {
                for (String how : new String[] {"double_click", "long_click"}) {
                    JSONObject r = click("text", text, how, true);
                    assertEquals(r.toString(), "not_visible", r.optString("error_code"));
                    assertEquals(r.toString(), "not_sent", r.getString("outcome"));
                }
                JSONObject r = run("drag", new JSONObject().put("from", text).put("x2", 100).put("y2", 100));
                assertEquals(r.toString(), "not_visible", r.optString("error_code"));
            }
            assertEquals(0, shadowOf(a.service).getGesturesDispatched().size());
            // It hides nothing of what is there, and what is fixed on the screen stays as it is.
            touched(click("text", "Fixed on the screen"), 260, 420);
            touched(click("text", "Footer"), 160, 385);
        }
    }

    /** A row that ends under the bar below its list, by its bounds: a click on the bar is still a touch. */
    @Test public void aRowThatItsListCutsOffIsNotUnderTheBar() throws Exception {
        for (boolean group : new boolean[] {false, true}) {
            Node row = control(web("button", 0, 280, 320, 340), "row").text("Row 5");
            if (group) row = web("genericContainer", 0, 280, 320, 340).add(control(web("button", 0, 282, 100, 298), "row").text("Row 5"));
            page(web("list", 0, 100, 320, 300).scroll().add(row), control(web("button", 0, 300, 320, 360), "bar").text("Pay"));
            JSONObject r = click("text", "Pay");
            touched(r, 160, 330);
            assertFalse(r.toString(), r.has("maybe_covered_by"));
        }
        // What of it shows over the bar does count.
        page(web("list", 0, 100, 320, 340).scroll().add(control(web("button", 0, 280, 320, 400), "row").text("Row 5")),
                control(web("button", 0, 300, 320, 360), "bar").text("Pay"));
        acted(click("text", "Pay"), "bar");
        // Some pages do not hear a click that is no touch. Where nothing comes of it, the answer says where to touch.
        idOf("Pay");
        JSONObject r = click("text", "Pay", "return_tree", true);
        assertTrue(r.toString(), r.getString("hint").endsWith("click there by x and y: 160, 330."));
        acted(r, "bar");
    }

    /** A page that is busy: so many of the reads that look for what is at a point take long. */
    @Implements(AccessibilityNodeInfo.class)
    public static final class BusyPage extends ShadowAccessibilityNodeInfo {
        static int slow;

        @Implementation
        protected AccessibilityNodeInfo getChild(int index) {
            if (slow > 0) {
                for (StackTraceElement e : new Throwable().getStackTrace()) {
                    if (!e.getClassName().equals(TouchPoint.class.getName())) continue;
                    slow--;
                    ShadowSystemClock.advanceBy(400, TimeUnit.MILLISECONDS);
                    break;
                }
            }
            return super.getChild(index);
        }
    }

    @Test
    @Config(shadows = BusyPage.class)
    public void whatWasNotLookedAtIsNotFree() throws Exception {
        BusyPage.slow = 0;
        Node ship = control(web("radioButton", 0, 400, 320, 440), "ship").text("Express");
        page(ship, control(web("button", 0, 380, 320, 470), "buy").text("Buy now"));
        BusyPage.slow = 1;
        acted(click("text", "Express"), "ship");
        // What needs a touch is looked at once more.
        BusyPage.slow = 1;
        JSONObject r = click("text", "Express", "double_click", true);
        assertEquals(r.toString(), "Buy now", r.getJSONObject("maybe_covered_by").getString("text"));
        BusyPage.slow = 99;
        r = click("text", "Express", "long_click", true);
        assertTrue(r.toString(), r.getString("maybe_covered_by").startsWith("unknown"));
        BusyPage.slow = 0;
        // In an app only what is certainly on top counts.
        screen(control(view("Button", 0, 400, 320, 440), "ship").text("Express"));
        BusyPage.slow = 99;
        assertFalse(click("text", "Express", "long_click", true).has("maybe_covered_by"));
        BusyPage.slow = 0;
    }

    @Test public void firefoxCallsEverythingClickable() throws Exception {
        Node para = control(view("android.view.View", 10, 40, 310, 200), "para").text("Words").add(
                control(view("android.view.View", 100, 100, 200, 140), "span").text("more"));
        screen(view("org.mozilla.geckoview.GeckoView", 0, 0, 320, 470).add(para, control(view("android.view.View", 0, 90, 320, 150), "b").text("b")));
        JSONObject r = click("text", "Words");
        touched(r, 160, 120);
        assertFalse(r.has("maybe_covered_by"));
    }

    // ---- apps

    private JSONObject refused(JSONObject r, String by) throws Exception {
        assertEquals(r.toString(), "not_sent", r.getString("outcome"));
        assertEquals(r.toString(), "obscured", r.getString("error_code"));
        assertEquals(r.toString(), by, r.getJSONObject("covered_by").getString("text"));
        assertTrue(r.toString(), r.getJSONObject("covered_by").getInt("node_id") > 0);
        assertEquals(0, shadowOf(a.service).getGesturesDispatched().size());
        assertNull(pressed);
        return r;
    }

    /** A plain label in a list, and a bar with a button that is drawn over the list. */
    private void bar(int listOrder, int barOrder) {
        screen(order(listOrder, view("RecyclerView", 0, 0, 320, 470).scroll().add(view("TextView", 20, 430, 200, 450).text("Row 9"))),
                order(barOrder, view("LinearLayout", 0, 410, 320, 470).add(
                        control(view("Button", 0, 410, 320, 470), "buy").text("Buy now"))));
    }

    @Test public void aLabelUnderABarIsNotTouched() throws Exception {
        bar(1, 2);
        refused(click("text", "Row 9"), "Buy now");
        refused(click("node_id", idOf("Row 9"), "long_click", true), "Buy now");
        refused(run("drag", new JSONObject().put("from", "Row 9").put("x2", 100).put("y2", 100)), "Buy now");
        // Where it ends does not matter: what the finger went down on has it until it lifts.
        assertEquals("sent", run("drag", new JSONObject().put("x1", 100).put("y1", 100).put("to", "Row 9").put("hold_ms", 0)).getString("outcome"));
        shadowOf(a.service).getGesturesDispatched().clear();
        // The bar's own button is an accessibility action as before.
        acted(click("text", "Buy now"), "buy");
    }

    @Test public void onlyWhatIsCertainlyOnTopRefuses() throws Exception {
        bar(2, 1);
        touched(click("text", "Row 9"), 110, 440);
        bar(0, 0); // Compose
        touched(click("text", "Row 9"), 110, 440);
    }

    @Test public void aFloatingButtonLeavesPartOfTheLabelFree() throws Exception {
        screen(order(1, view("TextView", 20, 400, 300, 440).text("Total 30")),
                order(2, control(view("ImageButton", 130, 390, 190, 450), "fab").desc("Compose")));
        JSONObject r = click("text", "Total 30");
        touched(r, 75, 420);
        assertEquals("gesture_bounds_fallback", r.getString("method"));
    }

    /** Many apps give their floating button no description. */
    @Test public void aButtonWithoutANameCountsToo() throws Exception {
        for (String cls : new String[] {"ImageButton", "View"}) {
            screen(order(1, view("RecyclerView", 0, 0, 320, 470).scroll().add(view("TextView", 130, 400, 190, 440).text("Row 9"))),
                    order(2, control(view(cls, 120, 390, 200, 450), "fab")));
            JSONObject r = click("text", "Row 9");
            if (cls.equals("View")) {
                touched(r, 160, 420);
            } else {
                assertEquals(r.toString(), "obscured", r.optString("error_code"));
                assertEquals("ImageButton", r.getJSONObject("covered_by").getString("class"));
            }
        }
    }

    @Test public void theClickAreaOfARowIsNoOtherControl() throws Exception {
        // An empty view over the texts of a row, one that says the same, and one that fills the row.
        for (Node area : new Node[] {view("View", 0, 100, 320, 160), view("View", 0, 100, 320, 160).desc("Dark mode, off"),
                view("View", 0, 100, 260, 160).desc("Open display options")}) {
            screen(view("FrameLayout", 0, 100, 320, 160).add(
                    order(1, view("TextView", 20, 110, 200, 150).text("Dark mode")), order(2, control(area, "area"))));
            touched(click("text", "Dark mode"), 110, 130);
        }
    }

    /** A flat layout has its click areas beside the texts they are for, and they can be a small part of it. */
    @Test public void aClickAreaInTheSameLayoutIsNoOtherControl() throws Exception {
        screen(view("ConstraintLayout", 0, 0, 320, 400).add(
                order(1, view("TextView", 20, 110, 100, 150).text("21 degrees")), order(2, view("TextView", 20, 200, 100, 240).text("Seoul")),
                order(3, control(view("View", 10, 100, 160, 160).desc("Open the weather"), "area"))));
        touched(click("text", "21 degrees"), 60, 130);
    }

    @Test public void aRowIsTouchedBesideItsOwnButton() throws Exception {
        screen(view("LinearLayout", 0, 100, 320, 200).click().id("row").add(
                view("TextView", 10, 110, 90, 130).text("Invoice"), view("Button", 120, 130, 200, 170).text("Pay").click()));
        touched(click("node_id", idOf("row"), "double_click", true), 60, 150);
        touched(click("text", "Invoice", "double_click", true), 50, 120);
        // A drag may start on a button in the row, as it always did.
        JSONObject drag = run("drag", new JSONObject().put("from_node_id", idOf("row")).put("x2", 160).put("y2", 400).put("hold_ms", 0));
        assertEquals(drag.toString(), "160,150", drag.getInt("x1") + "," + drag.getInt("y1"));
    }

    // ---- an app in a part of the screen

    private void half(Rect bounds, Node root) {
        a.clear();
        AccessibilityWindowInfo w = a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Shop", bounds, root);
        shadowOf(w).setActive(true);
        shadowOf(w).setFocused(true);
        shadowOf(a.service).setRootInActiveWindow(root.info);
        shadowOf(a.service).getGesturesDispatched().clear();
        pressed = null;
    }

    private JSONObject find(JSONObject p) throws Exception {
        return rpc.dispatch("find", p, SystemClock.uptimeMillis() + 5000, "test", 0);
    }

    @Test public void theRootOfAHalfIsNotTheControlOfItsLabels() throws Exception {
        for (int[] size : new int[][] {{320, 470}, {158, 470}, {158, 230}, {109, 470}}) {
            Rect b = new Rect(0, 0, size[0], size[1]);
            half(b, control(view("FrameLayout", 0, 0, size[0], size[1]), "root").add(
                    view("TextView", 10, 100, 100, 130).text("Continue"), view("TextView", 10, 150, 100, 180).text("Contents")));
            JSONObject r = click("text", "Continue");
            touched(r, 55, 115);
            assertEquals("TextView", r.getJSONObject("match").getString("class"));
            assertFalse(find(new JSONObject().put("text", "Continue")).getJSONArray("matches").getJSONObject(0).getBoolean("clickable"));
            assertEquals(2, find(new JSONObject().put("text", "Cont").put("clickable", false)).getInt("count"));
            assertEquals("ambiguous_selector", click("text", "Cont").getString("error_code"));
            // No row around the label either.
            assertEquals("no_match", click("text", "Contents", "within", "Continue").getString("error_code"));
        }
    }

    @Test public void aMenuWithOneRowIsStillPressed() throws Exception {
        half(new Rect(0, 0, 100, 60), view("FrameLayout", 0, 0, 100, 60).add(
                control(view("LinearLayout", 0, 0, 100, 60), "row").add(view("TextView", 10, 20, 90, 40).text("Delete"))));
        assertTrue(find(new JSONObject().put("text", "Delete")).getJSONArray("matches").getJSONObject(0).getBoolean("clickable"));
        acted(click("text", "Delete"), "row");
    }

    // ---- index

    @Test public void anIndexSaysWhereItsMatchIs() throws Exception {
        screen(view("TextView", 10, 20, 150, 60).text("Favorites"), control(view("Button", 10, 100, 150, 160), "tab").text("Favorites"),
                control(view("Button", 10, 400, 150, 460), "bottom").text("Favorites"));
        assertEquals("[10,100,150,160]", find(new JSONObject().put("text", "Favorites").put("index", 1))
                .getJSONArray("matches").getJSONObject(0).getJSONArray("bounds").toString());
        JSONObject r = click("text", "Favorites", "index", 1);
        assertEquals("a click counts the controls only", "[10,400,150,460]", r.getJSONObject("match").getJSONArray("bounds").toString());
        acted(r, "bottom");
        screen(control(view("Button", 10, 100, 150, 160), "tab").text("Favorites"));
        assertFalse(click("text", "Favorites").getJSONObject("match").has("bounds"));
    }

    // ---- a click that changed nothing

    private Node close, meal, note, status, area, shownWithKeyboard;
    private AccessibilityWindowInfo taskbar;

    /** The form of an expense; the question that its Close opens is on the screen but not in the tree. */
    private void form() throws Exception {
        close = web("button", 20, 40, 80, 80).click().text("Close");
        meal = web("checkBox", 20, 100, 60, 140).click().check(false).text("Meal");
        note = web("textField", 20, 160, 300, 200).click().edit().text("Lunch");
        status = web("staticText", 20, 220, 300, 260).text("Draft");
        Node bar = view("android.view.View", 0, 440, 320, 470).id("android:id/navigationBarBackground");
        area = web("rootWebArea", 0, 0, 320, 440).add(close, meal, note, status);
        screen(view("android.webkit.WebView", 0, 0, 320, 440).add(area), bar);
        shownWithKeyboard = bar;
        taskbar = a.window(AccessibilityWindowInfo.TYPE_SYSTEM, "Taskbar", new Rect(200, 445, 300, 465), null);
        idOf("Draft"); // reads the tree
    }

    private JSONObject clickWithTree(Object... more) throws Exception {
        Object[] keys = java.util.Arrays.copyOf(new Object[] {"text", "Close", "return_tree", true}, 4 + more.length);
        System.arraycopy(more, 0, keys, 4, more.length);
        JSONObject r = click(keys);
        assertEquals(r.toString(), "sent", r.getString("outcome"));
        assertTrue(r.toString(), r.has("screen"));
        return r;
    }

    private String noMatch() throws Exception {
        JSONObject r = click("text", "Discard");
        assertEquals(r.toString(), "no_match", r.getString("error_code"));
        return r.optString("hint");
    }

    @Test public void aClickThatChangedNothingSaysSo() throws Exception {
        form();
        assertEquals("", noMatch());
        form();
        // The touch gives the button the focus, and DroidPod shows that it is at work: neither is an effect.
        effect = () -> {
            close.focus();
            if (a.service.getWindows().size() == 2) {
                a.window(AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY, "DroidPod", new Rect(100, 0, 220, 20), null);
            }
        };
        JSONObject r = clickWithTree();
        assertTrue(r.toString(), r.getBoolean("tree_unchanged"));
        assertTrue(r.toString(), r.getString("hint").contains("phone_screenshot"));
        assertTrue(noMatch().contains("phone_screenshot"));
        assertTrue("still so", noMatch().contains("phone_screenshot"));
        r = clickWithTree();
        assertTrue("and again: " + r, r.getBoolean("tree_unchanged"));
        assertFalse("the advice comes once: " + r, r.has("hint"));
        status.text("Sent");
        idOf("Sent");
        assertEquals("the tree is another one now", "", noMatch());

        form();
        note.focus();
        idOf("Draft");
        effect = () -> {
            note.info.setFocused(false);
            close.focus();
            shownWithKeyboard.info.setVisibleToUser(false);
            shadowOf(taskbar).setBoundsInScreen(new Rect(0, 440, 320, 470));
        };
        assertTrue("the field lost the focus to the button", clickWithTree().getBoolean("tree_unchanged"));
        effect = () -> { };

        form();
        r = clickWithTree("return_screenshot", true);
        assertTrue(r.toString(), r.getBoolean("tree_unchanged"));
        assertFalse("the picture is there already: " + r, r.has("hint"));
        form();
        assertTrue(clickWithTree("long_click", true).getBoolean("tree_unchanged"));
    }

    /** A window that opened after the tree was read, such as that of a timer that rings, and closes with the click. */
    @Test public void aClickThatClosesAWindowOverTheAppDidSomething() throws Exception {
        form();
        boolean[] closes = {true};
        for (int i = 0; i < 2; i++) {
            Node dismiss = view("Button", 40, 10, 280, 60).click().text("Dismiss");
            AccessibilityWindowInfo rings = a.window(AccessibilityWindowInfo.TYPE_SYSTEM, "Timer", new Rect(20, 0, 300, 90), view("FrameLayout", 20, 0, 300, 90).add(dismiss));
            JSONObject there = find(new JSONObject().put("text", "Dismiss").put("window", rings.getId()));
            int id = there.getJSONArray("matches").getJSONObject(0).getInt("node_id");
            shadowOf(dismiss.info).setOnPerformActionListener((action, args) -> {
                if (closes[0]) a.service.getWindows().remove(rings);
                return true;
            });
            JSONObject r = click("node_id", id, "return_tree", true);
            assertEquals(r.toString(), "sent", r.optString("outcome"));
            assertFalse(r.toString(), closes[0] && (r.has("tree_unchanged") || r.has("hint")));
            closes[0] = false;
        }
    }

    /** Nor does what an earlier click did not do stand in the next answer. */
    @Test public void whatClosedAWindowEndsTheAdviceOfNoMatch() throws Exception {
        form();
        assertTrue(clickWithTree().getBoolean("tree_unchanged"));
        Node dismiss = view("Button", 40, 10, 280, 60).click().text("Dismiss");
        AccessibilityWindowInfo rings = a.window(AccessibilityWindowInfo.TYPE_SYSTEM, "Timer", new Rect(20, 0, 300, 90), view("FrameLayout", 20, 0, 300, 90).add(dismiss));
        int id = find(new JSONObject().put("text", "Dismiss").put("window", rings.getId())).getJSONArray("matches").getJSONObject(0).getInt("node_id");
        shadowOf(dismiss.info).setOnPerformActionListener((action, args) -> a.service.getWindows().remove(rings));
        JSONObject r = click("node_id", id, "return_tree", true);
        assertFalse(r.toString(), r.has("tree_unchanged"));
        assertEquals("", noMatch());
    }

    /** The advice of no_match is about the last input: one sent since, with no tree asked for, may have changed everything. */
    @Test public void anInputSinceEndsTheAdviceOfNoMatch() throws Exception {
        form();
        assertTrue(clickWithTree().getBoolean("tree_unchanged"));
        assertTrue(noMatch().contains("phone_screenshot"));
        effect = () -> status.text("Sent");
        assertEquals("sent", click("text", "Close").getString("outcome"));
        assertEquals("", noMatch());
    }

    @Test public void aClickThatChangedSomethingDoesNotSaySo() throws Exception {
        Runnable[] effects = {
            () -> status.text("Sent"),
            () -> meal.check(true),
            () -> meal.state("Loading"),
            () -> status.range(0, 100, 40),
            () -> status.error("Not a valid date"),
            () -> status.select(),
            () -> meal.disable(),
            () -> note.focus(),
            () -> note.text("Lunch!"),
            () -> status.info.setBoundsInScreen(new Rect(20, 230, 300, 270)),
            () -> a.window(AccessibilityWindowInfo.TYPE_SYSTEM, "", new Rect(20, 0, 300, 90), null), // a notification
            () -> a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Discard?", new Rect(40, 100, 280, 300), null),
            () -> a.window(AccessibilityWindowInfo.TYPE_INPUT_METHOD, "Keyboard", new Rect(0, 300, 320, 470), null),
            () -> toast("Copied"),
            // A panel whose text the browser keeps to itself: the tree has a line for it.
            () -> area.add(web("genericContainer", 0, 270, 320, 430)),
        };
        for (int i = 0; i < effects.length; i++) {
            form();
            effect = effects[i];
            JSONObject r = clickWithTree();
            assertFalse(i + ": " + r, r.has("tree_unchanged") || r.has("hint"));
            effect = () -> { };
        }
        // Too early to tell, or there is nothing to compare with.
        form();
        assertFalse(clickWithTree("settle", "fast").has("tree_unchanged"));
        assertFalse(clickWithTree("settle", "none").has("tree_unchanged"));
        form();
        click("text", "Close");
        assertFalse("two inputs since the last tree", clickWithTree().has("tree_unchanged"));
        A11y.reset();
        setup();
        page(control(web("button", 20, 40, 80, 80), "close").text("Close"));
        assertFalse("no tree before it", clickWithTree().has("tree_unchanged"));
    }

    private void toast(String text) {
        android.view.accessibility.AccessibilityEvent e = android.view.accessibility.AccessibilityEvent.obtain(
                android.view.accessibility.AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED);
        e.setClassName("android.widget.Toast");
        e.setPackageName(PKG);
        e.getText().add(text);
        a.service.onAccessibilityEvent(e);
    }

    /** A button under a bar that scrolls away is clicked by action. A toast says that it worked: no hint may say "click there" then. */
    @Test public void aToastTakesTheAdviceToClickAgainAway() throws Exception {
        for (boolean toast : new boolean[] {false, true}) {
            Node bar = control(web("button", 0, 300, 320, 360), "bar").text("Order now");
            page(web("list", 0, 100, 320, 340).scroll().add(control(web("button", 0, 280, 320, 400), "row").text("Row 5")), bar);
            shadowOf(bar.info).setOnPerformActionListener((action, args) -> {
                pressed = "bar";
                if (toast) toast("Order placed");
                return true;
            });
            idOf("Order now");
            JSONObject r = click("text", "Order now", "return_tree", true);
            assertEquals(r.toString(), "accessibility_action", r.getString("method"));
            assertEquals(r.toString(), toast, r.has("messages"));
            assertEquals(r.toString(), !toast, r.optString("hint").contains("click there by x and y"));
        }
    }

    /** The bar to buy is fixed at the bottom, but part of the main section; the short footer after that section is under it. */
    @Test public void aFooterUnderABarOfTheMainPart() throws Exception {
        Node bar = web("genericContainer", 0, 400, 320, 470).id("bar").add(control(web("button", 220, 410, 310, 460), "buy").text("Buy"));
        page(web("main", 0, 0, 320, 415).add(web("paragraph", 0, 10, 320, 390).add(web("staticText", 0, 10, 320, 390).text("Words")), bar),
                web("contentInfo", 0, 415, 320, 470).add(control(web("link", 10, 425, 200, 455), "terms").text("Terms")));
        JSONObject r = click("text", "Terms");
        acted(r, "terms");
    }

    /** The message box of a chat page is fixed over the messages, and a link of one lies under it. */
    @Test public void theTextInAFieldIsTheField() throws Exception {
        for (String role : new String[] {"textField", "genericContainer"}) {
            Node words = web("paragraph", 20, 410, 300, 440).add(web("staticText", 20, 410, 300, 440).text("Ask anything"));
            shadowOf(words.info).setOnPerformActionListener((action, args) -> {
                if (action == AccessibilityNodeInfo.ACTION_CLICK) pressed = "a paragraph, which takes no focus";
                return true;
            });
            page(web("main", 0, 0, 320, 470).add(control(web("link", 10, 405, 310, 450), "source").text("Source")),
                    control(web(role, 10, 400, 310, 460), "field").edit().add(words));
            JSONObject r = click("text", "Ask anything");
            acted(r, "field");
        }
    }

    /** A menu that is always there, such as the one at the side of an admin page, with its last item under a cookie notice. */
    @Test public void aMenuItemUnderANoticeAtTheBottom() throws Exception {
        page(web("menu", 0, 100, 150, 470).add(control(web("menuItem", 0, 420, 150, 460), "settings").text("Settings")),
                web("genericContainer", 0, 400, 320, 470).add(web("staticText", 0, 405, 200, 465).text("We use cookies"),
                        control(web("button", 230, 410, 310, 460), "ok").text("OK")));
        JSONObject r = click("text", "Settings");
        acted(r, "settings");
        // A row of a form that the view cuts off, under a list of choices that the page has opened over it.
        Node row = web("genericContainer", 0, 400, 320, 470).add(control(web("checkBox", 200, 410, 230, 440), "check").text("Default"));
        row.info.getExtras().putInt(WebScroll.BOTTOM, 520);
        page(web("listBox", 0, 300, 150, 470).add(control(web("listBoxOption", 0, 420, 150, 460), "purple").text("Purple")), row);
        touched(click("text", "Purple"), 75, 440);
    }

    /** An app with a bar of tabs fixed at the bottom, and a menu it opens over that, which comes last in the page. */
    @Test public void aMenuOpenedOverABarOfTabsIsTouched() throws Exception {
        Node tabs = web("genericContainer", 0, 420, 320, 470).add(control(web("link", 220, 425, 310, 465), "home").text("Home"));
        page(web("genericContainer", 0, 0, 320, 470).id("root").add(web("paragraph", 0, 10, 320, 400).add(web("staticText", 0, 10, 320, 390).text("Words")), tabs),
                web("menu", 0, 300, 150, 470).add(control(web("menuItem", 0, 425, 150, 465), "share").text("Share")));
        JSONObject r = click("text", "Share");
        touched(r, 75, 445);
    }
}
