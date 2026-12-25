package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.robolectric.Shadows.shadowOf;

import android.graphics.Rect;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction;
import android.view.accessibility.AccessibilityWindowInfo;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.util.ReflectionHelpers;

/**
 * Screens where a node says it is not visible and what is in it is: Compose
 * says so of the holder of every AndroidView while an accessibility service
 * runs. The layouts are the ones real apps showed on a phone.
 */
@RunWith(RobolectricTestRunner.class)
public class VisibilityTest {
    private static final String APP = "com.example.market";
    private static final String WORK = "com.acme.chat";
    private static final String SYSTEM_UI = "com.android.systemui";
    private static final String WEB_VIEW = "android.webkit.WebView";
    private static final String COMPOSE_VIEW = "androidx.compose.ui.platform.ComposeView";
    /** The holder's class as the library names it, and as one app's release build did. */
    private static final String[] HOLDERS = {"androidx.compose.ui.viewinterop.ViewFactoryHolder", "a.b.k"};

    @Before
    public void freshInstall() {
        TestApp.reset();
        A11y.reset();
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5));
    }

    private static Node view(String cls, int l, int t, int r, int b) {
        return Node.of(APP, cls.contains(".") ? cls : "android.widget." + cls, l, t, r, b);
    }

    private static Node holder(String cls, int l, int t, int r, int b) {
        return view(cls, l, t, r, b).invisible();
    }

    /** A Compose screen between its title and its bottom bar: whatever is given fills the middle. */
    private static Node composeScreen(Node middle) {
        return view("FrameLayout", 0, 0, 320, 470).add(
                view(COMPOSE_VIEW, 0, 0, 320, 470).add(
                        view("android.view.View", 0, 0, 320, 470).add(
                                view("TextView", 0, 0, 320, 40).text("Title"),
                                middle,
                                view("Button", 0, 430, 320, 470).click().text("Bottom bar"))));
    }

    /** A web page: the WebView, the page's own root in it, and the page's content. */
    private static Node webPage(Node... content) {
        return view(WEB_VIEW, 0, 40, 320, 430).add(
                view(WEB_VIEW, 0, 40, 320, 430).scroll().add(
                        view("ListView", 0, 40, 320, 430).add(content)));
    }

    private static Node item(int top, String name) {
        return view("Button", 0, top, 320, top + 60).click().text(name);
    }

    private static JSONObject read(A11y a, String params) throws Exception {
        return a.service.captureScreen(new JSONObject(params));
    }

    private static int count(A11y a, String text) throws Exception {
        return a.service.find(new JSONObject().put("text", text)).getInt("count");
    }

    /** The target a click on the selector goes to, as class@top, or the error code. */
    private static String target(A11y a, String params) throws Exception {
        JSONObject p = new JSONObject(params);
        Method m = PhoneAccessibilityService.class.getDeclaredMethod(
                "resolveSelector", Selector.class, boolean.class, boolean.class, JSONObject.class);
        m.setAccessible(true);
        try {
            AccessibilityNodeInfo n = (AccessibilityNodeInfo) m.invoke(
                    a.service, PhoneAccessibilityService.selectorFrom(p), false, false, p);
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            return ScreenTree.shortClass(n.getClassName()) + "@" + r.top;
        } catch (InvocationTargetException e) {
            if (!(e.getCause() instanceof BridgeException)) throw e;
            return ((BridgeException) e.getCause()).code;
        }
    }

    private static void assertInOrder(String seen, String... parts) {
        int at = -1;
        for (String part : parts) {
            int next = seen.indexOf(part);
            assertTrue(part + " is missing or out of order in\n" + seen, next > at);
            at = next;
        }
    }

    // ---- What is read

    @Test
    public void aWebPageInAComposeHolderIsRead() throws Exception {
        for (String cls : HOLDERS) {
            A11y a = new A11y();
            a.app("Market", composeScreen(holder(cls, 0, 40, 320, 430).id(APP + ":id/holder").add(
                    webPage(item(40, "Lamp 30,000"), item(100, "Chair 50,000")))));
            for (String params : new String[] {"{}", "{\"only_interactive\":false}",
                    "{\"format\":\"json\"}", "{\"format\":\"json\",\"only_interactive\":false}"}) {
                JSONObject screen = read(a, params);
                String seen = screen.toString();
                // What is in the holder stays between what comes before and after it.
                assertInOrder(seen, "Title", "Lamp 30,000", "Chair 50,000", "Bottom bar");
                assertFalse("the holder is not a line: " + seen, seen.contains("holder"));
                assertFalse(screen.getBoolean("truncated"));
            }
        }
    }

    @Test
    public void holdersInsideHoldersAreRead() throws Exception {
        // A pager of Compose pages inside a Compose screen, and a View in one of the pages.
        A11y a = new A11y();
        a.app("Market", composeScreen(holder("a.b.k", 0, 40, 320, 430).add(
                view("androidx.viewpager2.widget.ViewPager2", 0, 40, 320, 430).add(
                        view(COMPOSE_VIEW, 0, 40, 320, 430).add(
                                view("android.view.View", 0, 40, 320, 430).add(
                                        view("TextView", 0, 40, 320, 80).text("For you"),
                                        holder("a.b.k", 0, 80, 320, 140).add(
                                                holder("a.b.m", 0, 80, 320, 140).add(item(80, "Ad")))))))));
        assertInOrder(read(a, "{}").toString(), "Title", "For you", "Ad", "Bottom bar");
        assertEquals(1, count(a, "Ad"));
    }

    @Test
    public void thePagesOwnRootIsNotTheHost() throws Exception {
        // The root of the page has the WebView's class name; only the host's word settles what is hidden.
        A11y a = new A11y();
        a.app("Market", composeScreen(view(WEB_VIEW, 0, 40, 320, 430).add(
                view(WEB_VIEW, 0, 40, 320, 430).invisible().add(item(40, "Lamp")))));
        assertTrue(read(a, "{}").toString().contains("Lamp"));
        assertEquals(1, count(a, "Lamp"));
    }

    // ---- What stays hidden

    @Test
    public void contentOfAHiddenHostStaysHidden() throws Exception {
        // As seen on a phone: the host is transparent, and its content still says it is visible.
        Node page = webPage(item(40, "Secret"));
        page.invisible();
        Node oldCompose = view(COMPOSE_VIEW, 0, 40, 320, 430).invisible().add(
                view("android.view.View", 0, 40, 320, 430).add(item(40, "Secret")));
        // A release build renames the host, and a host of the app's own gives the name of its base class.
        Node renamed = view("a.b.c", 0, 40, 320, 430).invisible().add(
                view("android.view.View", 0, 40, 320, 430).compose().add(item(40, "Secret").compose()));
        Node custom = view("android.view.ViewGroup", 0, 40, 320, 430).invisible().add(
                view("android.view.View", 0, 40, 320, 430).compose().add(item(40, "Secret").compose()));
        // Compose says itself that a part of it is transparent; the View in there does not know.
        Node part = view("android.view.View", 0, 40, 320, 430).compose().invisible().add(
                holder(HOLDERS[1], 0, 40, 320, 430).add(item(40, "Secret")));
        for (Node host : new Node[] {page, oldCompose, renamed, custom, part}) {
            for (Node middle : new Node[] {
                    host,
                    view("FrameLayout", 0, 40, 320, 430).invisible().add(host),
                    holder(HOLDERS[0], 0, 40, 320, 430).add(host)}) {
                A11y a = new A11y();
                a.app("Market", composeScreen(middle));
                String seen = read(a, "{\"only_interactive\":false}").toString();
                assertFalse(seen, seen.contains("Secret"));
                assertInOrder(seen, "Title", "Bottom bar");
                assertEquals(0, count(a, "Secret"));
                assertEquals("no_match", target(a, "{\"text\":\"Secret\"}"));
            }
        }
    }

    @Test
    public void whatIsOffTheScreenStaysHidden() throws Exception {
        A11y a = new A11y();
        a.app("Market", composeScreen(view("FrameLayout", 0, 40, 320, 430).add(
                // Android cuts the bounds of what is scrolled away or collapsed down to nothing.
                holder(HOLDERS[0], 320, 40, 320, 430).add(item(40, "Next page")),
                view("FrameLayout", 0, 430, 320, 430).invisible().add(item(430, "Collapsed sheet")),
                view("FrameLayout", 0, 40, 320, 430).invisible().add(item(40, "Transparent").invisible()),
                view("TextView", 0, 40, 320, 80).invisible().text("Plain"))));
        String seen = read(a, "{\"only_interactive\":false}").toString();
        for (String gone : new String[] {"Next page", "Collapsed sheet", "Transparent", "Plain"}) {
            assertFalse(seen, seen.contains(gone));
            assertEquals(gone, 0, count(a, gone));
        }
    }

    /** Chrome calls a row that a list of the page hides visible, with bounds where other things are. */
    @Test
    public void whatAWebPageHidesHasNoPlaceOnTheScreen() throws Exception {
        A11y a = new A11y();
        Node[] rows = {item(60, "Above"), item(180, "Middle"), item(270, "Half"), item(330, "Out")};
        Node menu = view("Button", 200, 350, 300, 390).click().text("Fixed");
        Node list = view("ListView", 0, 100, 320, 300).scroll().id("list").add(rows).add(menu);
        Node page = view(WEB_VIEW, 0, 40, 320, 430).add(view("TextView", 0, 300, 320, 430).text("Footer"), list);
        for (Node n : new Node[] {page, list, menu, rows[0], rows[1], rows[2], rows[3]}) {
            n.info.getExtras().putCharSequence("AccessibilityNodeInfo.chromeRole", "x");
        }
        for (int i : new int[] {0, 3}) rows[i].info.getExtras().putBoolean("AccessibilityNodeInfo.offscreen", true);
        a.app("Market", view("FrameLayout", 0, 0, 320, 470).add(page));

        String[] places = {"offscreen", "[0,180,320,240]", "[0,270,320,300]", "offscreen", "[200,350,300,390]"};
        String[] names = {"Above", "Middle", "Half", "Out", "Fixed"};
        String tree = read(a, "{}").getString("tree");
        JSONArray nodes = read(a, "{\"format\":\"json\"}").getJSONArray("nodes");
        JSONArray items = items(a, "{\"within\":\"#list\",\"max_scrolls\":0}");
        for (int i = 0; i < names.length; i++) {
            assertTrue(tree, tree.contains("Button \"" + names[i] + "\" click " + places[i]));
            JSONObject found = a.service.find(new JSONObject().put("text", names[i])).getJSONArray("matches").getJSONObject(0);
            JSONObject read = null, item = null;
            for (int j = 0; j < nodes.length(); j++) if (names[i].equals(nodes.getJSONObject(j).optString("text"))) read = nodes.getJSONObject(j);
            for (int j = 0; j < items.length(); j++) if (names[i].equals(items.getJSONObject(j).getString("text"))) item = items.getJSONObject(j);
            for (JSONObject o : new JSONObject[] {found, read, item}) {
                boolean out = places[i].equals("offscreen");
                assertEquals(o.toString(), out, o.optBoolean("offscreen"));
                assertEquals(o.toString(), out ? "[]" : places[i], o.getJSONArray("bounds").toString());
            }
        }
    }

    /** Whether the line of each scrolling area says that it goes on below, and the same in JSON. */
    private static String goesOn(A11y a) throws Exception {
        StringBuilder text = new StringBuilder(), json = new StringBuilder();
        for (String l : read(a, "{}").getString("tree").split("\n")) {
            if (l.contains(" scroll")) text.append(l.replaceAll(".*#(\\w+).*", "$1")).append(l.contains(" scroll (more below) [") ? " more, " : " -, ");
        }
        JSONArray nodes = read(a, "{\"format\":\"json\"}").getJSONArray("nodes");
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.getJSONObject(i);
            if (n.has("scrollable")) json.append(n.getString("res_id")).append(n.optBoolean("more_below") ? " more, " : " -, ");
        }
        assertEquals(text.toString(), json.toString());
        return text.toString();
    }

    /** A web page of 100 to 400 with these things below its edge, where Chrome gives them no height. */
    private static Node[] below(int... tops) {
        Node[] out = new Node[tops.length];
        for (int i = 0; i < tops.length; i++) {
            out[i] = view("Button", 0, 400, 320, 400).text("Below " + i).invisible();
            out[i].info.getExtras().putInt("AccessibilityNodeInfo.unclippedTop", tops[i]);
            out[i].info.getExtras().putInt("AccessibilityNodeInfo.unclippedBottom", tops[i] + 50);
        }
        return out;
    }

    private static Node chrome(Node n) {
        n.info.getExtras().putCharSequence("AccessibilityNodeInfo.chromeRole", n.info.getClassName().equals(WEB_VIEW) ? "rootWebArea" : "x");
        for (Node k : n.kids()) chrome(k);
        return n;
    }

    /** The message box of a page lay below the edge, and a client that did not know typed into the chat. */
    @Test
    public void aWebPageSaysThatItGoesOnBelow() throws Exception {
        Node sheet = below(400)[0].add(below(420, 440, 460, 480));
        Node chips = view("ListView", 0, 350, 320, 400).scroll().id("chips").add(below(410, 410, 410, 410));
        chips.info.addAction(AccessibilityAction.ACTION_SCROLL_RIGHT);
        Node rows = view("ListView", 0, 150, 320, 250).scroll().id("rows").add(item(150, "In"), item(260, "Out 1"), item(320, "Out 2"), item(380, "Out 3"));
        for (int i = 1; i < 4; i++) rows.kids().get(i).info.getExtras().putBoolean("AccessibilityNodeInfo.offscreen", true);
        Node far = view("ListView", 0, 150, 320, 250).scroll().id("rows").add(item(150, "In"));
        for (int i = 0; i < 3; i++) far.add(view("Button", 0, 250, 320, 250).text("Far " + i).invisible());
        Node[] above = {item(100, "Top").invisible(), item(100, "Top 2").invisible(), item(100, "Top 3").invisible()};
        Object[][] pages = {
            {"page more, ", below(410, 470, 530)},
            // Deeper in the page, as a section that the edge cuts.
            {"page more, ", new Node[] {view("View", 0, 300, 320, 400).add(below(410, 470)), below(700)[0]}},
            {"page -, ", new Node[] {item(340, "Last")}},
            {"page -, ", above},
            // Closed bars, and a closed sheet right below the edge.
            {"page -, ", below(410, 600)},
            {"page -, ", new Node[] {sheet, below(400)[0], below(430)[0], below(400)[0]}},
            // A row that goes on to the side is no area of its own: what is below it is below the page.
            {"page more, chips -, ", new Node[] {chips}},
            // A list in the page: what it hides near its edge is in the tree as a line, what is farther away is not.
            {"page -, rows -, ", new Node[] {rows}},
            {"page -, rows more, ", new Node[] {far}},
        };
        for (Object[] p : pages) {
            A11y a = new A11y();
            Node page = view(WEB_VIEW, 0, 100, 320, 400).scroll().id("page").add(item(100, "First")).add((Node[]) p[1]);
            // Chrome offers this at the end of a page as well.
            page.info.addAction(AccessibilityAction.ACTION_SCROLL_DOWN);
            Node view = view(WEB_VIEW, 0, 100, 320, 400).add(chrome(page));
            a.app("Market", view("FrameLayout", 0, 0, 320, 470).add(view));
            assertEquals(p[0], goesOn(a));
        }

        // Firefox marks nothing and does not tell its end.
        A11y a = new A11y();
        Node page = view(WEB_VIEW, 0, 100, 320, 400).scroll().id("page").add(below(410, 470, 530));
        page.info.addAction(AccessibilityAction.ACTION_SCROLL_DOWN);
        a.app("Market", view("FrameLayout", 0, 0, 320, 470).add(page));
        assertEquals("page -, ", goesOn(a));
    }

    /** At its end a page can keep a closed sheet below the edge, with all that is in it. The browser says where it stands. */
    @Test
    public void aWebPageAtItsEndDoesNotGoOnForAClosedSheet() throws Exception {
        int[] sheet = {410, 470, 530, 590};
        Object[][] steps = {
            // Where the page stands, or -1 when nothing was said; whether something is above; what is below; the line.
            {-1, true, sheet, "page more, "},
            {500, true, sheet, "page more, "},
            {1000, true, sheet, "page -, "},
            // The next page in the window: it is at its top, and nothing was said of it.
            {-1, false, sheet, "page more, "},
            {1000, true, sheet, "page -, "},
            // The next rows came since.
            {-1, true, new int[] {410, 470, 760, 820, 880}, "page more, "},
            {500, true, sheet, "page more, "},
        };
        A11y a = new A11y();
        for (Object[] s : steps) {
            Node page = view(WEB_VIEW, 0, 100, 320, 400).scroll().id("page").add(item(100, "First")).add(below((int[]) s[2]));
            if ((boolean) s[1]) page.add(view("Button", 0, 100, 320, 100).text("Above").invisible());
            ReflectionHelpers.setField(a, "nextWindowId", 5);
            a.clear().app("Market", view("FrameLayout", 0, 0, 320, 470).add(view(WEB_VIEW, 0, 100, 320, 400).add(chrome(page))));
            for (String of : new String[] {WEB_VIEW, "android.view.View"}) {
                if ((int) s[0] < 0) break;
                AccessibilityEvent e = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_SCROLLED);
                e.setClassName(of);
                // A list in the page says the same of itself, and that is not the page.
                e.setScrollY(of.equals(WEB_VIEW) ? (int) s[0] : 1000 - (int) s[0]);
                e.setMaxScrollY(1000);
                ReflectionHelpers.setField(android.view.accessibility.AccessibilityRecord.class, e, "mSourceWindowId", 5);
                a.service.onAccessibilityEvent(e);
            }
            assertEquals(Arrays.asList(s[0], s[1]).toString(), s[3], goesOn(a));
        }
    }

    /** The area of a page that scrolls in place of the page can hold the closed sheet as well, and no event says where it stands. */
    @Test
    public void aListInAWebPageAtItsEndDoesNotGoOnForAClosedSheet() throws Exception {
        Object[][] steps = {
            // Whether something is above; where the things below its edge at 400 begin; the line.
            {false, new int[] {410, 470, 530, 590}, "main more, "},
            {true, new int[] {410, 470, 530, 590}, "main -, "},
            {true, new int[] {410, 470, 760, 820, 880}, "main more, "},
        };
        for (Object[] s : steps) {
            A11y a = new A11y();
            Node main = view("android.view.View", 0, 100, 320, 400).scroll().id("main").add(item(100, "First")).add(below((int[]) s[1]));
            if ((boolean) s[0]) main.add(view("Button", 0, 100, 320, 100).text("Above").invisible());
            a.app("Market", view("FrameLayout", 0, 0, 320, 470).add(view(WEB_VIEW, 0, 100, 320, 400).add(chrome(view(WEB_VIEW, 0, 100, 320, 400).add(main)))));
            assertEquals(s[0].toString(), s[2], goesOn(a));
        }
    }

    @Test
    public void aListOfAnAppSaysThatItGoesOnBelow() throws Exception {
        A11y a = new A11y();
        Node down = view("ScrollView", 0, 0, 320, 100).scroll().id("down"), list = view("RecyclerView", 0, 100, 320, 190).scroll().id("list"),
            ended = view("RecyclerView", 0, 190, 320, 270).scroll().id("ended"), across = view("RecyclerView", 0, 270, 320, 340).scroll().id("across"),
            home = view("ScrollView", 0, 340, 320, 400).scroll().id("home"), third = view("ScrollView", 0, 400, 320, 440).scroll().id("third"),
            fourth = view("ScrollView", 0, 440, 320, 470).scroll().id("fourth");
        for (Node n : new Node[] {down, third, fourth}) n.info.addAction(AccessibilityAction.ACTION_SCROLL_DOWN);
        for (Node n : new Node[] {list, across, home}) n.info.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD);
        ended.info.addAction(AccessibilityAction.ACTION_SCROLL_BACKWARD);
        for (Node n : new Node[] {list, ended}) n.info.setCollectionInfo(AccessibilityNodeInfo.CollectionInfo.obtain(40, 1, false));
        across.info.setCollectionInfo(AccessibilityNodeInfo.CollectionInfo.obtain(1, 40, false));
        a.app("Settings", view("FrameLayout", 0, 0, 320, 470).add(down, list, ended, across, home, third, fourth));
        // Only the three largest say so, and a pager that calls itself a ScrollView does not.
        assertEquals("down more, list more, ended -, across -, home -, third more, fourth -, ", goesOn(a));
    }

    /** The row at the edge of a wheel shows a few pixels: Chrome does not call it hidden, and no touch hits it. */
    @Test
    public void theRowAtTheEdgeOfAWebListIsNotMissing() throws Exception {
        A11y a = new A11y();
        Node[] rows = {item(44, "20"), item(180, "25"), item(240, "30"), item(296, "35"), item(330, "40"),
            // Pages keep words for screen readers in a pixel, and some draw a row twice.
            view("TextView", 0, 200, 1, 201).text("Pixel"), item(297, "25"), view("View", 0, 297, 320, 340)};
        Node wheel = view("ListView", 0, 100, 320, 300).scroll().id("minute").add(rows);
        Node other = view("ListView", 0, 340, 320, 430).scroll().id("hour").add(item(426, "25"));
        Node page = view(WEB_VIEW, 0, 40, 320, 430).add(wheel, other);
        List<Node> web = new ArrayList<>(Arrays.asList(rows));
        web.addAll(Arrays.asList(page, wheel, other, other.kids().get(0)));
        for (Node n : web) n.info.getExtras().putCharSequence("AccessibilityNodeInfo.chromeRole", "x");
        rows[4].info.getExtras().putBoolean("AccessibilityNodeInfo.offscreen", true);
        a.app("Market", view("FrameLayout", 0, 0, 320, 470).add(page));

        for (String p : new String[] {"{}", "{\"only_interactive\":false}"}) {
            StringBuilder lines = new StringBuilder();
            String tree = read(a, p).getString("tree");
            for (String l : tree.split("\n")) if (l.contains("\"")) lines.append(l.replaceAll("^\\[\\d+\\] | click", "")).append('\n');
            assertEquals("Button \"20\" offscreen\nButton \"25\" [0,180,320,240]\nButton \"30\" [0,240,320,300]\n"
                    + "Button \"35\" offscreen\nButton \"40\" offscreen\nButton \"25\" offscreen\n", lines.toString());
        }
        // A search goes by what is there, as before.
        JSONObject found = a.service.find(new JSONObject().put("text", "35")).getJSONArray("matches").getJSONObject(0);
        assertEquals(found.toString(), "[0,296,320,300]", found.getJSONArray("bounds").toString());
    }

    /** The text a search of the screen did not find, and which way its answer sends the client. */
    private static String further(A11y a, String text) throws Exception {
        JSONObject found = a.service.find(new JSONObject().put("text", text));
        assertEquals(found.toString(), 0, found.getInt("count"));
        JSONObject waited = a.service.waitFor(new JSONObject().put("text", text).put("timeout_ms", 0).put("return_tree", false),
                SystemClock.uptimeMillis() + 20_000);
        assertFalse(waited.toString(), waited.getBoolean("matched"));
        assertEquals(found.optString("hint"), waited.optString("hint"));
        String hint = found.optString("hint");
        return hint.contains("scroll down") ? "down" : hint.contains("scroll up") ? "up" : hint;
    }

    /** A browser lists all of a long page and cuts the bounds of what is not on the screen off at its edge. */
    @Test
    public void aTextFurtherDownThePageIsNotCalledMissing() throws Exception {
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, "com.x8bit.bitwarden").commit();
        A11y a = new A11y();
        Node secret = Node.of("com.x8bit.bitwarden", "android.widget.TextView", 0, 430, 320, 430).text("Vault entry").invisible();
        Node page = webPage(view("TextView", 0, 40, 320, 40).text("Row 1").invisible(), item(100, "Row 2"),
                view("TextView", 0, 430, 320, 430).text("Row 3 · Submitted").invisible(),
                view("EditText", 0, 430, 320, 430).edit().text("A draft").invisible(),
                view("TextView", 0, 200, 320, 200).text("In a closed section").invisible(),
                view("TextView", 0, 100, 0, 160).text("In a closed menu").invisible(),
                view("TextView", 0, 0, 0, 0).text("Nowhere").invisible(), secret);
        a.app("Market", view("FrameLayout", 0, 0, 320, 470).add(page));
        assertEquals("down", further(a, "Row 3"));
        assertEquals("up", further(a, "Row 1"));
        for (String no : new String[] {"Row 4", "In a closed", "Nowhere", "Vault entry"}) assertEquals(no, "", further(a, no));
        assertEquals("a wait for a text leaves out fields", "", a.service.waitFor(new JSONObject("{\"text\":\"A draft\","
                + "\"timeout_ms\":0,\"return_tree\":false}"), SystemClock.uptimeMillis() + 20_000).optString("hint"));
        assertEquals("", a.service.waitFor(new JSONObject("{\"text\":\"Row 3\",\"exact\":true,"
                + "\"timeout_ms\":0,\"return_tree\":false}"), SystemClock.uptimeMillis() + 20_000).optString("hint"));

        PhoneAccessibilityService.instance = a.service;
        JSONObject click = new RpcDispatcher(a.service).dispatch("click", new JSONObject("{\"text\":\"Row 3\",\"return_tree\":false}"),
                SystemClock.uptimeMillis() + 20_000, "test", 0);
        assertEquals(click.toString(), "no_match", click.getString("error_code"));
        assertTrue(click.toString(), click.optString("hint").contains("scroll down"));

        // A page that has come to its end one way keeps nothing there but a closed sheet or banner.
        AccessibilityNodeInfo scroller = page.kids().get(0).info;
        scroller.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
        assertEquals("down", further(a, "Row 3"));
        assertEquals("at its top", "", further(a, "Row 1"));
        // The same within the list that scrolls; what is said of another place would be a guess.
        page.kids().get(0).id("list").kids().get(0).kids().get(1).id("row");
        click = new RpcDispatcher(a.service).dispatch("click", new JSONObject("{\"text\":\"Row 3\",\"within\":\"#list\",\"return_tree\":false}"),
                SystemClock.uptimeMillis() + 20_000, "test", 0);
        assertTrue(click.toString(), click.getString("error_code").equals("no_match") && click.optString("hint").contains("scroll down"));
        for (String[] in : new String[][] {{"#list", "down"}, {"#row", ""}, {"#nowhere", ""}, {"Row", ""}}) {
            String hint = a.service.find(new JSONObject().put("text_regex", "^Row 3").put("within", in[0])).optString("hint");
            assertEquals(in[0] + hint, in[1].equals("down"), hint.contains("scroll down"));
        }
        scroller.removeAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
        scroller.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP);
        assertEquals("at its end", "", further(a, "Row 3"));
        assertEquals("up", further(a, "Row 1"));
        // So does a page that does not scroll.
        scroller.setScrollable(false);
        assertEquals("", further(a, "Row 3"));
    }

    // ---- Limits

    /** A node that is not visible, with a child that is not either. */
    private static Node hiddenPair(int top, int bottom) {
        return view("FrameLayout", 0, top, 320, bottom).invisible().add(view("View", 0, top, 320, bottom).invisible());
    }

    @Test
    public void hiddenNodesNeverTakeThePlaceOfVisibleOnes() throws Exception {
        int max = PhoneAccessibilityService.MAX_VISIT;
        TestApp.prefs().edit().putBoolean(Prefs.KEY_SENSITIVE_GUARD, true).commit();

        // A long page: far more nodes below the screen than a read looks at.
        Node page = view("FrameLayout", 0, 0, 320, 470);
        for (int i = 0; i < max + 1; i++) page.add(hiddenPair(470, 470));
        A11y a = new A11y();
        a.app("Page", page.add(item(0, "On screen")));
        JSONObject screen = read(a, "{}");
        assertTrue(screen.toString().contains("On screen"));
        assertFalse("nothing on screen was left out", screen.getBoolean("truncated"));
        assertEquals(1, count(a, "On screen"));
        a.service.guardPixels();

        // As many as the limit allows under a transparent overlay, then one more.
        for (int hidden : new int[] {max, max + 1}) {
            Node root = view("FrameLayout", 0, 0, 320, 470);
            for (int i = 0; i < hidden; i++) root.add(hiddenPair(0, 470));
            a.clear().app("Overlay", root.add(item(0, "On screen")));
            screen = read(a, "{}");
            assertTrue(screen.toString().contains("On screen"));
            assertEquals("says when it did not look everywhere", hidden > max, screen.getBoolean("truncated"));
            assertEquals(1, count(a, "On screen"));
            if (hidden > max) {
                refuses(a, "screenshot_failed");
            } else {
                a.service.guardPixels();
            }
        }
    }

    // ---- Selectors

    @Test
    public void selectorsReachIntoAHolderAndNeverStopAtIt() throws Exception {
        // A clickable card in Compose around a holder that claims to be clickable as well.
        Node card = view("android.view.View", 0, 40, 320, 100).click().add(
                holder(HOLDERS[0], 0, 50, 320, 90).click().add(view("TextView", 0, 60, 320, 80).text("Open chat")));
        A11y a = new A11y();
        a.app("Market", composeScreen(card));
        assertEquals(1, count(a, "Open chat"));
        assertEquals("the card, not the holder", "View@40", target(a, "{\"text\":\"Open chat\"}"));
        assertEquals("the holder itself matches nothing", "no_match",
                target(a, "{\"class\":\"ViewFactoryHolder\"}"));
        // An id from the tree can be used afterwards.
        JSONObject found = a.service.find(new JSONObject("{\"text\":\"Open chat\"}"));
        int id = found.getJSONArray("matches").getJSONObject(0).getInt("node_id");
        Method resolve = PhoneAccessibilityService.class.getDeclaredMethod("resolveNode", int.class);
        resolve.setAccessible(true);
        assertEquals("Open chat", ((AccessibilityNodeInfo) resolve.invoke(a.service, id)).getText().toString());
    }

    @Test
    public void withinFindsTheRowAroundAHolder() throws Exception {
        // Each row: a label drawn by a View, and a button of the row's own.
        Node list = view("android.view.View", 0, 40, 320, 430).scroll();
        for (int i = 0; i < 3; i++) {
            int top = 40 + i * 60;
            list.add(view("android.view.View", 0, top, 320, top + 60).add(
                    holder(HOLDERS[0], 0, top, 200, top + 60).add(
                            view("LinearLayout", 0, top, 200, top + 60).add(
                                    view("TextView", 0, top, 200, top + 30).text("Item " + i))),
                    view("Button", 220, top, 310, top + 50).click().text("Remove")));
        }
        A11y a = new A11y();
        a.app("Market", composeScreen(list));
        assertEquals("ambiguous_selector", target(a, "{\"text\":\"Remove\"}"));
        assertEquals("Button@100", target(a, "{\"text\":\"Remove\",\"within\":\"Item 1\"}"));

        // Without a list the row is the nearest clickable node around the label: the card, never the holder.
        a.clear().app("Market", composeScreen(view("android.view.View", 0, 40, 320, 100).click().add(
                holder(HOLDERS[0], 0, 40, 200, 100).click().add(view("TextView", 0, 40, 200, 70).text("Lamp")),
                view("Button", 220, 40, 310, 90).click().text("Remove"))));
        assertEquals("Button@40", target(a, "{\"text\":\"Remove\",\"within\":\"Lamp\"}"));
    }

    // ---- Lists

    private static JSONArray items(A11y a, String params) throws Exception {
        return a.service.readList(new JSONObject(params), SystemClock.uptimeMillis() + 45_000).getJSONArray("items");
    }

    @Test
    public void readListReadsAListInAHolder() throws Exception {
        A11y a = new A11y();
        a.app("Market", composeScreen(holder(HOLDERS[0], 0, 40, 320, 430).add(
                webPage(item(40, "Lamp"), item(100, "Chair"), item(160, "Desk")))));
        JSONArray rows = items(a, "{\"max_scrolls\":0}");
        assertEquals(rows.toString(), 3, rows.length());
        assertEquals("Lamp", rows.getJSONObject(0).getString("text"));
        assertEquals("Desk", rows.getJSONObject(2).getString("text"));
    }

    @Test
    public void readListReadsRowsThatAreHolders() throws Exception {
        // A Compose list with an ad drawn by a View among its rows, and one further down, off the screen.
        Node list = view("android.view.View", 0, 40, 320, 430).scroll().add(
                view("android.view.View", 0, 40, 320, 100).click().add(view("TextView", 0, 50, 320, 90).text("Lamp")),
                holder(HOLDERS[0], 0, 100, 320, 160).add(
                        view("LinearLayout", 0, 100, 320, 160).add(
                                view("TextView", 0, 100, 160, 160).text("Ad"),
                                view("Button", 160, 100, 320, 160).click().text("Install"))),
                view("android.view.View", 0, 160, 320, 220).click().add(view("TextView", 0, 170, 320, 210).text("Desk")),
                holder(HOLDERS[0], 0, 430, 320, 430).add(view("LinearLayout", 0, 430, 320, 430).invisible().add(
                        view("TextView", 0, 430, 160, 430).text("Later ad").invisible())));
        A11y a = new A11y();
        a.app("Market", composeScreen(list));
        JSONArray rows = items(a, "{\"max_scrolls\":0}");
        assertEquals(rows.toString(), 3, rows.length());
        assertEquals("Lamp", rows.getJSONObject(0).getString("text"));
        assertEquals("Ad | Install", rows.getJSONObject(1).getString("text"));
        assertEquals("Desk", rows.getJSONObject(2).getString("text"));
    }

    // ---- Waiting for the screen to settle

    private static String layoutSignature(A11y a) {
        return ReflectionHelpers.callInstanceMethod(a.service, "layoutSignature",
                ReflectionHelpers.ClassParameter.from(PhoneAccessibilityService.Watch.class, null),
                ReflectionHelpers.ClassParameter.from(java.util.Map.class, null));
    }

    @Test
    public void movementInsideAHolderIsNoticed() throws Exception {
        Node sheet = item(300, "Pay");
        Node[] screens = {composeScreen(holder(HOLDERS[0], 0, 40, 320, 430).add(sheet)),
                composeScreen(view(WEB_VIEW, 0, 40, 320, 430).invisible().add(sheet))};
        for (int i = 0; i < screens.length; i++) {
            A11y a = new A11y();
            a.app("Market", screens[i]);
            sheet.info.setBoundsInScreen(new Rect(0, 300, 320, 360));
            String before = layoutSignature(a);
            assertEquals(before, layoutSignature(a));
            sheet.info.setBoundsInScreen(new Rect(0, 200, 320, 260));
            String after = layoutSignature(a);
            if (i == 0) {
                assertNotEquals("a sheet slides up inside the holder", before, after);
            } else {
                assertEquals("nothing on screen moved", before, after);
            }
        }
    }

    @Test
    public void transparentLayersDoNotHideMovementFromTheSample() throws Exception {
        // More views in a layer left behind at alpha 0 than the sample holds, and a sheet a few levels down.
        Node layer = view("FrameLayout", 0, 0, 320, 470).invisible();
        for (int i = 0; i < 100; i++) layer.add(hiddenPair(0, 470));
        Node sheet = item(300, "Pay");
        Node wrapped = view("FrameLayout", 0, 0, 320, 470).add(
                view("FrameLayout", 0, 0, 320, 470).add(view("FrameLayout", 0, 0, 320, 470).add(sheet)));
        for (Node[] order : new Node[][] {{layer, wrapped}, {wrapped, layer}}) {
            A11y a = new A11y();
            a.app("Market", view("FrameLayout", 0, 0, 320, 470).add(order));
            sheet.info.setBoundsInScreen(new Rect(0, 300, 320, 360));
            String before = layoutSignature(a);
            sheet.info.setBoundsInScreen(new Rect(0, 200, 320, 260));
            String after = layoutSignature(a);
            assertNotEquals(before, after);
            layer.info.setBoundsInScreen(new Rect(0, 100, 320, 470));
            assertEquals("the layer itself moving changes nothing on screen",
                    after, layoutSignature(a));
            layer.info.setBoundsInScreen(new Rect(0, 0, 320, 470));
        }
    }

    // ---- Sensitive App Guard

    private static void refuses(A11y a, String code) throws Exception {
        try {
            a.service.guardPixels();
        } catch (BridgeException e) {
            assertEquals(code, e.code);
            return;
        }
        fail("not refused: " + code);
    }

    @Test
    public void aProtectedAppsViewInAHolderIsLeftOutAndNotCaptured() throws Exception {
        TestApp.prefs().edit().putBoolean(Prefs.KEY_SENSITIVE_GUARD, true).commit();
        Prefs.saveSensitiveApps(TestApp.app(), Prefs.sensitiveApps(TestApp.app()).protect(WORK));
        A11y a = new A11y();
        a.app("Home", composeScreen(holder(HOLDERS[0], 0, 40, 320, 430).add(
                item(40, "Weather"),
                Node.of(WORK, "android.widget.FrameLayout", 0, 100, 320, 160).add(
                        Node.of(WORK, "android.widget.TextView", 0, 100, 320, 160).text("Payroll is late")))));
        JSONObject screen = read(a, "{\"only_interactive\":false}");
        assertTrue(screen.toString().contains("Weather"));
        assertFalse(screen.toString().contains("Payroll"));
        assertEquals(1, screen.getInt("hidden_protected"));
        assertEquals(0, count(a, "Payroll"));
        refuses(a, "blocked_app");

        // A holder of the protected app itself is not looked into, and does not count while it shows nothing.
        a.clear().app("Home", composeScreen(Node.of(WORK, HOLDERS[0], 0, 40, 320, 430).invisible().add(
                item(40, "Payroll is late"))));
        screen = read(a, "{\"only_interactive\":false}");
        assertFalse(screen.toString().contains("Payroll"));
        assertFalse(screen.has("hidden_protected"));
        assertEquals(0, count(a, "Payroll"));
    }

    @Test
    public void aProtectedNotificationInAStatusBarHolderIsNotCaptured() throws Exception {
        // Android 17 draws its status bar with Compose, and the old views sit in a holder there.
        Set<String> hidden = new HashSet<>();
        GuardText.add(hidden, "Your code is 493817");
        ReflectionHelpers.setStaticField(NotificationBridgeService.class, "protectedTexts", GuardText.freeze(hidden));
        TestApp.prefs().edit().putBoolean(Prefs.KEY_SENSITIVE_GUARD, true).commit();
        for (String text : new String[] {"Your code is 493817", "Your order shipped"}) {
            A11y a = new A11y();
            a.window(AccessibilityWindowInfo.TYPE_SYSTEM, "Status bar", new Rect(0, 0, 320, 24),
                    Node.of(SYSTEM_UI, "android.widget.FrameLayout", 0, 0, 320, 24).add(
                            Node.of(SYSTEM_UI, HOLDERS[0], 0, 0, 320, 24).invisible().add(
                                    Node.of(SYSTEM_UI, "android.widget.TextView", 0, 0, 320, 24).text(text))));
            a.app("Market", composeScreen(item(40, "Lamp")));
            if (text.contains("code")) {
                refuses(a, "blocked_notification");
            } else {
                a.service.guardPixels();
            }
        }
    }

    @Test
    public void droidPodsOwnSecretsStayOutOfAHolderToo() throws Exception {
        String own = BridgeService.PACKAGE;
        String code = Prefs.getPairingCode(TestApp.app());
        A11y a = new A11y();
        a.app("DroidPod", Node.of(own, "android.widget.FrameLayout", 0, 0, 320, 470).add(
                Node.of(own, HOLDERS[0], 0, 0, 320, 470).invisible().add(
                        Node.of(own, "android.widget.TextView", 0, 0, 320, 40).text("Code " + code),
                        Node.of(own, "android.widget.LinearLayout", 0, 40, 320, 400).id(own + ":id/activity_log").add(
                                Node.of(own, "android.widget.TextView", 0, 40, 320, 80).text("Other Agent tapped")))));
        for (String params : new String[] {"{}", "{\"format\":\"json\",\"only_interactive\":false}"}) {
            String seen = read(a, params).toString();
            assertTrue(seen, seen.contains("Code "));
            assertFalse(seen, seen.contains(code) || seen.contains("Other Agent") || seen.contains("hidden_protected"));
        }
        assertEquals(0, count(a, "Other Agent tapped"));
        assertEquals(0, count(a, code));
    }
}
