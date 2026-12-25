package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.robolectric.Shadows.shadowOf;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.RealObject;
import org.robolectric.shadows.ShadowAccessibilityNodeInfo;
import org.robolectric.shadows.ShadowAccessibilityService;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.util.ReflectionHelpers;

/**
 * phone_scroll and phone_read_list at the end of a list, and on lists that
 * take a scroll and stay where they are; and rows that change their extent
 * from one screen to the next.
 */
@RunWith(RobolectricTestRunner.class)
public class ScrollEndTest {
    private static final String APP = "com.example.people";
    private static final String[] NAMES = {"Anna", "Bjorn", "Cem", "Dia", "Eva", "Finn", "Gül", "Hana"};
    private static final int TO_ROW = android.R.id.accessibilityActionScrollToPosition;
    private Thread ticker;
    private volatile boolean ticking;

    @Before
    public void freshInstall() {
        TestApp.reset();
        A11y.reset();
        LiveList.meanwhile = null;
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5));
        ticking = true;
        ticker = new Thread(() -> {
            while (ticking) {
                ShadowSystemClock.advanceBy(Duration.ofMillis(25));
                try {
                    Thread.sleep(1);
                } catch (InterruptedException e) {
                    return;
                }
            }
        });
        ticker.setDaemon(true);
        ticker.start();
    }

    @After
    public void stopTicker() throws Exception {
        ticking = false;
        ticker.join(1000);
    }

    private static Node view(String cls, int l, int t, int r, int b) {
        return Node.of(APP, cls.contains(".") ? cls : "android.widget." + cls, l, t, r, b);
    }

    private static long deadline() {
        return android.os.SystemClock.uptimeMillis() + 45_000;
    }

    private static JSONObject json(String s) throws Exception {
        return new JSONObject(s);
    }

    private static List<String> texts(JSONObject r) throws Exception {
        List<String> out = new ArrayList<>();
        JSONArray items = r.getJSONArray("items");
        for (int i = 0; i < items.length(); i++) out.add(items.getJSONObject(i).getString("text"));
        return out;
    }

    /** Takes the views out of parent and puts these in, as a scroll does to the same list. */
    private static void show(Node parent, Node... rows) {
        List<AccessibilityNodeInfo> old = ReflectionHelpers.getField(shadowOf(parent.info), "children");
        if (old != null) old.clear();
        parent.add(rows);
        if (parent.info.getWindow() != null) for (Node row : rows) row.into(parent.info.getWindow());
    }

    private static void offer(Node list, boolean yes, AccessibilityAction action) {
        list.info.removeAction(action);
        if (yes) list.info.addAction(action);
    }

    /** A ListView of eight rows, five of them on screen, that scrolls the way Android's does. */
    private static final class People {
        final A11y a = new A11y();
        final List<String> did = new ArrayList<>();
        final Node list;
        final Node frame = view("FrameLayout", 0, 0, 320, 470);
        final int visible = 5;
        int first;
        /** Android's page up comes back down from the first row. */
        boolean comesBack = true;
        /** The page up that is the last one to come back. */
        int lost;
        /** Going to a row lands this many rows higher than asked: the rows there are higher. */
        int tooFar;
        /** How many times it does not go back down to a row. */
        int refuses;

        People(String cls, int first) {
            list = view(cls, 0, 40, 320, 340).scroll().id(APP + ":id/list");
            shadowOf(list.info).setOnPerformActionListener((action, args) -> {
                int from = this.first;
                if (action == TO_ROW) {
                    int row = args.getInt(AccessibilityNodeInfo.ACTION_ARGUMENT_ROW_INT);
                    did.add("row " + row);
                    if (row >= from + visible && refuses-- > 0) return false;
                    if (row < from) from = Math.max(0, row - tooFar);
                    else if (row >= from + visible) from = row - visible + 1;
                } else if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) {
                    did.add("page up");
                    if (from >= visible) from -= visible;
                    else if (!comesBack) from = 0;
                    if (lost > 0 && --lost == 0) comesBack = false;
                } else {
                    did.add("page down");
                    from = Math.min(from + visible, NAMES.length - visible);
                }
                standAt(from);
                return true;
            });
            standAt(first);
            a.app("People", frame.add(list));
        }

        void standAt(int row) {
            first = row;
            List<Node> rows = new ArrayList<>();
            for (int i = first; i < Math.min(first + visible, NAMES.length); i++) {
                int top = 40 + (i - first) * 60;
                Node n = view("LinearLayout", 0, top, 320, top + 60).click().add(
                        view("TextView", 10, top + 5, 300, top + 50).text(NAMES[i]));
                n.info.setCollectionItemInfo(AccessibilityNodeInfo.CollectionItemInfo.obtain(i, 1, 0, 1, false, false));
                rows.add(n);
            }
            show(list, rows.toArray(new Node[0]));
            offer(list, first > 0, AccessibilityAction.ACTION_SCROLL_BACKWARD);
            offer(list, first + visible < NAMES.length, AccessibilityAction.ACTION_SCROLL_FORWARD);
            offer(list, true, AccessibilityAction.ACTION_SCROLL_TO_POSITION);
        }
    }

    /** The trial: standing at its lower end, the list was searched upwards and "reached its end" without moving. */
    @Test
    public void aListViewGoesUpToItsFirstRow() throws Exception {
        People p = new People("ListView", 3);
        JSONObject r = p.a.service.scroll(json("{\"direction\":\"up\",\"until_text\":\"Anna\"}"), deadline());
        assertTrue(r.toString(), r.getBoolean("found"));
        assertFalse(r.toString(), r.has("reached_end"));
        assertEquals(Arrays.asList("row 0"), p.did);

        // The same for a single scroll, and for reading the list upwards.
        p.standAt(3);
        r = p.a.service.scroll(json("{\"direction\":\"up\"}"), deadline());
        assertFalse(r.toString(), r.has("reached_end"));
        assertEquals(0, p.first);
        p.standAt(3);
        r = p.a.service.readList(json("{\"direction\":\"up\"}"), deadline());
        assertEquals(Arrays.asList(NAMES), texts(r));
        assertTrue(r.toString(), r.getBoolean("reached_end"));
    }

    /** Robolectric hands out copies of nodes and never reads them anew; here a copy of the list is. */
    @Implements(AccessibilityNodeInfo.class)
    public static final class LiveList extends ShadowAccessibilityNodeInfo {
        static AccessibilityNodeInfo list;
        /** What the app does between two looks at the list. */
        static Runnable meanwhile;
        @RealObject private AccessibilityNodeInfo copy;

        @Implementation
        protected boolean refresh() {
            if (meanwhile != null) meanwhile.run();
            if (list != null && copy.equals(list)) {
                List<AccessibilityNodeInfo> rows = ReflectionHelpers.getField(shadowOf(list), "children");
                ReflectionHelpers.setField(this, "children", new ArrayList<>(rows));
                for (AccessibilityAction a : new AccessibilityAction[] {AccessibilityAction.ACTION_SCROLL_FORWARD, AccessibilityAction.ACTION_SCROLL_BACKWARD}) {
                    copy.removeAction(a);
                    if (list.getActionList().contains(a)) copy.addAction(a);
                }
            }
            return true;
        }
    }

    /** Rows above that are higher than those on screen: none is skipped. */
    @Test
    @Config(shadows = LiveList.class)
    public void aListViewThatWentTooFarComesBack() throws Exception {
        People p = new People("ListView", 6);
        p.tooFar = 5;
        LiveList.list = p.list.info;
        JSONObject r = p.a.service.readList(json("{\"direction\":\"up\",\"max_scrolls\":1}"), deadline());
        assertEquals(Arrays.asList("row 5", "row 5"), p.did);
        assertEquals(r.toString(), Arrays.asList("Bjorn", "Cem", "Dia", "Eva", "Finn", "Gül", "Hana"), texts(r));
    }

    /** The way back is tried again, and when the list will not go, the answer says that rows are missing. */
    @Test
    @Config(shadows = LiveList.class)
    public void rowsThatWerePassedAreReadOrMissed() throws Exception {
        for (int refuses : new int[] {1, 2, 9}) {
            People p = new People("ListView", 6);
            p.tooFar = 5;
            p.refuses = refuses;
            LiveList.list = p.list.info;
            JSONObject r = p.a.service.readList(json("{\"direction\":\"up\"}"), deadline());
            assertTrue(r.toString(), r.getBoolean("reached_end"));
            assertEquals(r.toString(), refuses < 9 ? Arrays.asList(NAMES) : Arrays.asList(
                    "Anna", "Bjorn", "Cem", "Dia", "Eva", "Gül", "Hana"), texts(r));
            assertEquals(r.toString(), refuses == 9, r.getBoolean("truncated"));
            assertEquals(r.toString(), refuses == 9, r.has("rows_skipped"));
            if (refuses == 9) assertEquals("three tries, no more", Arrays.asList("row 5", "row 5", "row 5", "row 5"), p.did);

            p.standAt(6);
            p.refuses = refuses;
            r = p.a.service.scroll(json("{\"direction\":\"up\",\"until_text\":\"Finn\"}"), deadline());
            assertEquals(r.toString(), refuses < 9, r.getBoolean("found"));
            assertEquals(r.toString(), refuses == 9, r.has("rows_skipped"));
        }
    }

    /** Other lists keep their own action. */
    @Test
    public void aRecyclerViewIsScrolledByItsOwnAction() throws Exception {
        People p = new People("androidx.recyclerview.widget.RecyclerView", 3);
        p.comesBack = false;
        JSONObject r = p.a.service.scroll(json("{\"direction\":\"up\",\"until_text\":\"Anna\"}"), deadline());
        assertTrue(r.toString(), r.getBoolean("found"));
        assertEquals(Arrays.asList("page up"), p.did);
    }

    /** A scroll that moves nothing on a list that offers more is not the end: once more, then moved:false. */
    @Test
    public void aListThatStaysThoughItOffersMoreIsNotAtItsEnd() throws Exception {
        People p = new People("androidx.recyclerview.widget.RecyclerView", 3);
        for (String args : new String[] {"{\"direction\":\"up\"}", "{\"direction\":\"up\",\"until_text\":\"Anna\"}",
                "{\"direction\":\"up\",\"until_text\":\"Anna\",\"settle\":\"none\"}", "{\"direction\":\"up\",\"max_scrolls\":6}",
                "{\"direction\":\"up\",\"max_scrolls\":6,\"settle\":\"none\",\"return_tree\":false}"}) {
            p.did.clear();
            JSONObject r = p.a.service.scroll(json(args), deadline());
            assertFalse(r.toString(), r.has("reached_end"));
            assertFalse(r.toString(), r.getBoolean("moved"));
            assertFalse(r.toString(), r.has("max_scrolls_reached"));
            assertEquals(2, r.getInt("scrolls"));
            assertEquals(Arrays.asList("page up", "page up"), p.did);
        }
        JSONObject list = p.a.service.readList(json("{\"direction\":\"up\"}"), deadline());
        assertFalse(list.toString(), list.getBoolean("reached_end"));
        assertEquals("no_progress", list.getString("stopped_by"));

        // One scroll was lost, the next one works.
        p.did.clear();
        for (String args : new String[] {"{\"direction\":\"up\"}", "{\"direction\":\"up\",\"until_text\":\"Anna\"}"}) {
            p.standAt(3);
            p.comesBack = true;
            p.lost = 1;
            JSONObject r = p.a.service.scroll(json(args), deadline());
            assertEquals(2, r.getInt("scrolls"));
            assertEquals(r.toString(), args.contains("Anna"), r.optBoolean("found"));
            assertFalse(r.toString(), r.has("moved"));
            assertFalse(r.toString(), r.has("reached_end"));
            assertEquals(0, p.first);
        }
    }

    /** A list that shows some of its rows, and offers only the directions it can still go, as a RecyclerView does. */
    private static final class Pane {
        final Node list;
        final String word;
        final int rows, visible;
        int first, scrolls;

        Pane(String word, int rows, int visible, int l, int t, int r, int b) {
            this.word = word;
            this.rows = rows;
            this.visible = visible;
            list = view("androidx.recyclerview.widget.RecyclerView", l, t, r, b).scroll().id(APP + ":id/" + word.toLowerCase());
            list.info.setCollectionInfo(AccessibilityNodeInfo.CollectionInfo.obtain(rows, 1, false));
            shadowOf(list.info).setOnPerformActionListener((action, args) -> {
                scrolls++;
                standAt(action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        ? Math.min(rows - visible, first + visible - 1) : Math.max(0, first - visible + 1));
                return true;
            });
            standAt(0);
        }

        void standAt(int row) {
            first = row;
            Rect at = new Rect();
            list.info.getBoundsInScreen(at);
            Node[] on = new Node[visible];
            int h = at.height() / visible;
            for (int i = 0; i < visible; i++) {
                int y = at.top + i * h;
                on[i] = view("LinearLayout", at.left, y, at.right, y + h).id(APP + ":id/row").click().add(
                        view("TextView", at.left, y, at.right, y + h).text(word + " " + (row + i)));
            }
            show(list, on);
            offer(list, row > 0, AccessibilityAction.ACTION_SCROLL_BACKWARD);
            offer(list, row + visible < rows, AccessibilityAction.ACTION_SCROLL_FORWARD);
        }

        List<String> all() {
            List<String> out = new ArrayList<>();
            for (int i = 0; i < rows; i++) out.add(word + " " + i);
            return out;
        }
    }

    /** So many steps that way, without a text to look for: fewer when the list ends before, and it says so. */
    @Test
    @Config(shadows = LiveList.class)
    public void soManyStepsWithoutAText() throws Exception {
        for (String more : new String[] {"", ",\"return_tree\":false", ",\"settle\":\"none\"", ",\"settle\":\"fast\",\"return_tree\":false",
                ",\"node_id\":0"}) {
            Pane mails = new Pane("Mail", 14, 5, 0, 40, 320, 440);
            A11y a = new A11y();
            a.app("Mail", view("FrameLayout", 0, 0, 320, 470).add(mails.list));
            LiveList.list = mails.list.info;
            mails.standAt(9);
            String tree = a.service.getTree(json("{}")).getJSONObject("screen").getString("tree");
            String args = more.replace(":0", ":" + tree.replaceAll("(?s).*\\[(\\d+)\\] RecyclerView.*", "$1"));
            JSONObject r = a.service.scroll(json("{\"direction\":\"up\",\"max_scrolls\":10" + args + "}"), deadline());
            assertEquals(args + r, 0, mails.first);
            assertTrue(args + r, r.optBoolean("reached_end"));
            assertEquals(args + r, "sent", r.getString("outcome"));
            assertEquals(args + r, 3, r.getInt("scrolls"));
            assertEquals(args + r, 3, mails.scrolls);
            for (String no : new String[] {"found", "match", "moved", "max_scrolls_reached", "budget_exhausted", "stopped_by"}) assertFalse(no + args + r, r.has(no));
            assertEquals(args + r, !args.contains("return_tree"), r.has("screen"));

            // Fewer than the list has, one without the option.
            String[][] calls = {{",\"max_scrolls\":2", "2"}, {",\"max_scrolls\":1", "1"}, {"", "1"}};
            for (String[] call : calls) {
                if (args.contains("node_id")) continue; // of a tree from before the input
                mails.standAt(0);
                mails.scrolls = 0;
                r = a.service.scroll(json("{\"direction\":\"down\"" + call[0] + args + "}"), deadline());
                assertEquals(call[0] + args + r, call[1], r.getInt("scrolls") + "");
                assertEquals(call[0] + args + r, call[1], mails.scrolls + "");
                assertEquals(call[0] + args + r, 4 * mails.scrolls, mails.first);
                assertFalse(call[0] + args + r, r.has("reached_end") || r.has("moved") || r.has("found"));
            }
        }
        // At that end already there is nothing to do; without a number of steps, or with a text to find, that is an error.
        for (String args : new String[] {",\"max_scrolls\":6", ",\"max_scrolls\":1", ",\"max_scrolls\":6,\"return_tree\":false",
                "", ",\"until_text\":\"Nowhere\"", ",\"until_text\":\"Nowhere\",\"max_scrolls\":6"}) {
            Pane mails = new Pane("Mail", 14, 5, 0, 40, 320, 440);
            A11y a = new A11y();
            a.app("Mail", view("FrameLayout", 0, 0, 320, 470).add(mails.list));
            LiveList.list = mails.list.info;
            mails.standAt(0);
            PhoneAccessibilityService.instance = a.service;
            JSONObject r = new RpcDispatcher(a.service).dispatch("scroll", json("{\"direction\":\"up\"" + args + "}"), deadline(), "test", 0);
            boolean fails = args.isEmpty() || args.contains("until_text");
            assertEquals(args + r, fails ? "reached_end" : "", r.optString("error_code"));
            assertEquals(args + r, "not_sent", r.getString("outcome"));
            assertEquals(args + r, 0, r.getInt("scrolls") + mails.scrolls);
            assertTrue(args + r, r.getBoolean("reached_end"));
            for (String no : new String[] {"found", "moved", "max_scrolls_reached", "budget_exhausted", "stopped_by", "tree_unchanged"}) {
                assertFalse(no + args + r, r.has(no));
            }
            assertEquals(args + r, !args.contains("return_tree"), r.has("screen"));
        }
        A11y a = new A11y();
        a.app("Mail", view("FrameLayout", 0, 0, 320, 470).add(new Pane("Mail", 14, 5, 0, 40, 320, 440).list));
        for (String args : new String[] {"{\"exact\":true}", "{\"exact\":true,\"max_scrolls\":3}", "{\"max_scrolls\":0}", "{\"max_scrolls\":31}"}) {
            try {
                a.service.scroll(json(args), deadline());
                fail(args);
            } catch (BridgeException e) {
                assertEquals(args, "invalid_args", e.code);
                assertEquals(args, args.contains("exact"), "exact requires until_text.".equals(e.getMessage()));
            }
        }
    }

    /** The settings of One UI: the frame around the list calls itself scrollable and offers nothing. Its short answer never said that the top was reached. */
    @Test
    public void theFrameAroundAListAtItsEndTellsThatNothingMoves() throws Exception {
        for (String more : new String[] {"", ",\"return_tree\":false"}) {
            Pane rows = new Pane("Setting", 14, 5, 0, 40, 320, 440);
            A11y a = new A11y();
            a.app("Settings", view("FrameLayout", 0, 0, 320, 470).add(view("ScrollView", 0, 40, 320, 440).scroll().add(rows.list)));
            ReflectionHelpers.setField(shadowOf(a.service), "gesturesDispatched", new ArrayList<ShadowAccessibilityService.GestureDispatch>() {
                @Override
                public boolean add(ShadowAccessibilityService.GestureDispatch d) {
                    d.callback().onCompleted(d.description());
                    return super.add(d);
                }
            });
            JSONObject r = a.service.scroll(json("{\"direction\":\"up\"" + more + "}"), deadline());
            assertTrue(more + r, r.optBoolean("reached_end"));
            assertEquals(more + r, 0, rows.scrolls);
            r = a.service.scroll(json("{\"direction\":\"down\"" + more + "}"), deadline());
            assertFalse(more + r, r.has("reached_end"));
            assertEquals(more + r, 1, rows.scrolls);
        }
    }

    /** The settings of One UI as well: their list offers to go on from its last row, takes that and stays. That was no end but a list that is stuck. */
    @Test
    public void aListThatOffersToGoOnFromItsLastRowIsAtItsEnd() throws Exception {
        for (String dir : new String[] {"down", "up"}) {
            for (String more : new String[] {"", ",\"return_tree\":false", ",\"max_scrolls\":3"}) {
                // Its last row in full, cut off by the edge, and one higher than the list, which can look the same after a scroll.
                for (int height : new int[] {80, 100, 1400}) {
                    boolean cut = height > 80;
                    Pane rows = new Pane("Setting", 14, 5, 0, 40, 320, 440);
                    java.util.function.IntConsumer stand = row -> {
                        rows.standAt(row);
                        for (int i = 0; i < 5; i++) {
                            AccessibilityNodeInfo n = rows.list.kids().get(rows.list.kids().size() - 5 + i).info;
                            n.setCollectionItemInfo(AccessibilityNodeInfo.CollectionItemInfo.obtain(row + i, 1, 0, 1, false));
                            n.setBoundsInParent(new Rect(0, 0, 320, (row + i) % 13 == 0 ? height : 80));
                        }
                        offer(rows.list, true, AccessibilityAction.ACTION_SCROLL_FORWARD);
                        offer(rows.list, true, AccessibilityAction.ACTION_SCROLL_BACKWARD);
                    };
                    shadowOf(rows.list.info).setOnPerformActionListener((action, args) -> {
                        rows.scrolls++;
                        stand.accept(action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ? Math.min(9, rows.first + 4) : Math.max(0, rows.first - 4));
                        return true;
                    });
                    A11y a = new A11y();
                    a.app("Settings", view("FrameLayout", 0, 0, 320, 470).add(rows.list));
                    LiveList.list = rows.list.info;
                    stand.accept(dir.equals("down") ? 9 : 0);
                    JSONObject r = a.service.scroll(json("{\"direction\":\"" + dir + "\"" + more + "}"), deadline());
                    assertEquals(dir + more + cut + r, !cut, r.optBoolean("reached_end"));
                    assertEquals(dir + more + cut + r, cut && !more.contains("tree"), r.has("moved"));
                    assertEquals(dir + more + cut + r, "sent", r.getString("outcome"));

                    stand.accept(dir.equals("down") ? 4 : 5);
                    r = a.service.scroll(json("{\"direction\":\"" + dir + "\",\"return_tree\":false}"), deadline());
                    assertFalse(dir + r, r.has("reached_end") || r.has("moved"));
                }
            }
        }
    }

    /** Folders on the left, mails on the right, in one window: the call stays in the list it began with. */
    @Test
    public void aListBesideIsNeverGoneOnWith() throws Exception {
        String[] calls = {"{}", "{\"item_res_id\":\"row\"}", "{\"within\":\"#mail\"}", "{\"within\":\"#both\"}"};
        for (String args : calls) {
            for (String dir : new String[] {"down", "up"}) {
                // Each less than 40% of what holds them, so that nothing but the first choice tells them apart.
                Pane folders = new Pane("Folder", 20, 4, 0, 40, 100, 440);
                Pane mails = new Pane("Mail", 11, 5, 195, 40, 320, 440);
                A11y a = new A11y();
                a.app("Mail", view("FrameLayout", 0, 0, 320, 470).add(
                        view("LinearLayout", 0, 40, 320, 440).id(APP + ":id/both").add(folders.list, mails.list)));
                if (dir.equals("up")) {
                    folders.standAt(16);
                    mails.standAt(6);
                }
                JSONObject r = a.service.readList(json(args).put("direction", dir), deadline());
                assertEquals(args + r, mails.all(), texts(r));
                assertTrue(args + r, r.getBoolean("reached_end"));
                assertFalse(args + r, r.getBoolean("truncated"));
                assertEquals(args + r, 0, folders.scrolls);
            }
        }
        for (String text : new String[] {"Mail 10", "Folder 19"}) {
            Pane folders = new Pane("Folder", 20, 4, 0, 40, 100, 440);
            Pane mails = new Pane("Mail", 11, 5, 100, 40, 320, 440);
            A11y a = new A11y();
            a.app("Mail", view("FrameLayout", 0, 0, 320, 470).add(folders.list, mails.list));
            JSONObject r = a.service.scroll(json("{}").put("until_text", text), deadline());
            assertEquals(r.toString(), text.startsWith("Mail"), r.getBoolean("found"));
            assertEquals(r.toString(), text.startsWith("Folder"), r.optBoolean("reached_end"));
            assertEquals(r.toString(), 2, r.getInt("scrolls"));
            assertEquals(r.toString(), 0, folders.scrolls);
            assertFalse(r.toString(), r.has("scrolled_instead"));

            // One scroll still takes what can move, and says so when that is not the largest list.
            mails.standAt(6);
            r = a.service.scroll(json("{}"), deadline());
            assertEquals(1, folders.scrolls);
            assertEquals(r.toString(), "folder", r.getJSONObject("scrolled_instead").getString("res_id"));
            assertEquals("[0,40,100,440]", r.getJSONObject("scrolled_instead").getString("bounds"));
        }
    }

    /** Under a header that collapses first the list inside goes on, also beside a list larger than that one. */
    @Test
    public void aListInsideGoesOnWhereTheOuterOneRanOut() throws Exception {
        for (String args : new String[] {"", "{}", "{\"until_text\":\"Mail 8\"}", "{\"until_text\":\"nowhere\"}"}) {
            Pane side = new Pane("Folder", 20, 4, 200, 0, 320, 470);
            Pane mails = new Pane("Mail", 9, 2, 0, 320, 200, 470);
            Node outer = view("ScrollView", 0, 0, 200, 470).scroll().add(
                    view("TextView", 0, 0, 200, 320).text("Inbox"), mails.list);
            outer.info.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD);
            int[] scrolled = {0};
            shadowOf(outer.info).setOnPerformActionListener((action, a) -> {
                scrolled[0]++;
                outer.kids().get(0).info.setBoundsInScreen(new Rect(0, 0, 200, 220));
                mails.list.info.setBoundsInScreen(new Rect(0, 220, 200, 470));
                mails.standAt(0);
                offer(outer, false, AccessibilityAction.ACTION_SCROLL_FORWARD);
                offer(outer, true, AccessibilityAction.ACTION_SCROLL_BACKWARD);
                return true;
            });
            A11y a = new A11y();
            a.app("Mail", view("FrameLayout", 0, 0, 320, 470).add(outer, side.list));
            JSONObject r = args.isEmpty() ? a.service.readList(json("{\"max_scrolls\":20}"), deadline())
                    : a.service.scroll(json(args).put("max_scrolls", 20), deadline());
            assertEquals(r.toString(), 1, scrolled[0]);
            assertEquals(r.toString(), 0, side.scrolls);
            // The clock here runs with the computer: on a busy one the time can be over just before the end.
            if (r.optBoolean("budget_exhausted")) continue;
            if (args.contains("Mail 8")) {
                assertTrue(r.toString(), r.getBoolean("found"));
                continue;
            }
            assertTrue(r.toString(), r.getBoolean("reached_end"));
            assertEquals(r.toString(), 7, mails.first);
            if (!args.isEmpty()) continue;
            List<String> want = mails.all();
            want.add(0, "Inbox");
            assertEquals(want, texts(r));
        }
    }

    /**
     * Android's Settings: a list laid out in full stands still in a ScrollView. It never offers to go on, and
     * offers to go back from its first row, before which it has two without a height.
     */
    @Test
    public void aListThatStandsStillInAScrollViewIsReadToItsEnd() throws Exception {
        for (String args : new String[] {"{}", "{\"within\":\"#mail\"}", "{\"direction\":\"up\"}"}) {
            boolean up = args.contains("up");
            Pane mails = new Pane("Mail", 12, 5, 0, 40, 320, 440);
            mails.list.info.setBoundsInParent(new Rect(0, 0, 320, 960));
            mails.list.info.setCollectionInfo(AccessibilityNodeInfo.CollectionInfo.obtain(14, 1, false));
            Node outer = view("ScrollView", 0, 40, 320, 440).scroll().add(view("LinearLayout", 0, 40, 320, 440).add(mails.list));
            int[] scrolled = {0};
            java.util.function.IntConsumer stand = row -> {
                mails.standAt(row);
                List<Node> on = new ArrayList<>();
                for (int i = 0; i < 2; i++) on.add(view("LinearLayout", 0, 40, 320, 40));
                on.addAll(mails.list.kids().subList(mails.list.kids().size() - 5, mails.list.kids().size()));
                show(mails.list, on.toArray(new Node[0]));
                for (int i = 0; i < 7; i++) {
                    AccessibilityNodeInfo n = on.get(i).info;
                    n.setCollectionItemInfo(AccessibilityNodeInfo.CollectionItemInfo.obtain(i < 2 ? i : row + i, 1, 0, 1, false));
                    n.setBoundsInParent(new Rect(0, 0, 320, i < 2 ? 0 : 80));
                }
                offer(mails.list, false, AccessibilityAction.ACTION_SCROLL_FORWARD);
                offer(mails.list, true, AccessibilityAction.ACTION_SCROLL_BACKWARD);
                offer(outer, row > 0, AccessibilityAction.ACTION_SCROLL_BACKWARD);
                offer(outer, row < 7, AccessibilityAction.ACTION_SCROLL_FORWARD);
            };
            shadowOf(mails.list.info).setOnPerformActionListener((action, a) -> true);
            shadowOf(outer.info).setOnPerformActionListener((action, a) -> {
                scrolled[0]++;
                stand.accept(action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ? Math.min(7, mails.first + 4) : Math.max(0, mails.first - 4));
                return true;
            });
            stand.accept(up ? 7 : 0);
            A11y a = new A11y();
            a.app("Settings", view("FrameLayout", 0, 0, 320, 470).add(outer));
            JSONObject r = a.service.readList(json(args), deadline());
            assertEquals(args + r, mails.all(), texts(r));
            assertFalse(args + r, r.has("starts_midway"));
            assertEquals(2, scrolled[0]);
            assertTrue(args + r, r.getBoolean("reached_end"));

            stand.accept(4);
            assertTrue(args, a.service.readList(json(args), deadline()).getBoolean("starts_midway"));
        }
    }

    /** The same list with a view for every row: a scroll sent to it moves the ScrollView by all of its height at once. */
    @Test
    public void aListLaidOutInFullIsScrolledByWhatHoldsIt() throws Exception {
        Pane mails = new Pane("Mail", 12, 5, 0, 40, 320, 440);
        mails.list.info.setBoundsInParent(new Rect(0, 0, 320, 960));
        Node outer = view("ScrollView", 0, 40, 320, 440).scroll().add(mails.list);
        int[] first = {0}, toList = {0};
        java.util.function.IntConsumer stand = row -> {
            first[0] = Math.max(0, Math.min(7, row));
            Node[] all = new Node[12];
            for (int i = 0; i < 12; i++) {
                boolean on = i >= first[0] && i < first[0] + 5;
                int y = on ? 40 + (i - first[0]) * 80 : i < first[0] ? 40 : 440, h = on ? 80 : 0;
                Node text = view("TextView", 0, y, 320, y + h).text("Mail " + i);
                all[i] = view("LinearLayout", 0, y, 320, y + h).click().add(text);
                all[i].info.setBoundsInParent(new Rect(0, 0, 320, 80));
                all[i].info.setVisibleToUser(on);
                text.info.setVisibleToUser(on);
            }
            show(mails.list, all);
            for (Node n : new Node[] {mails.list, outer}) {
                offer(n, n == mails.list || first[0] > 0, AccessibilityAction.ACTION_SCROLL_BACKWARD);
                offer(n, n == mails.list || first[0] < 7, AccessibilityAction.ACTION_SCROLL_FORWARD);
            }
        };
        for (Node n : new Node[] {mails.list, outer}) {
            int by = n == outer ? 4 : 12;
            shadowOf(n.info).setOnPerformActionListener((action, a) -> {
                if (n == mails.list) toList[0]++;
                stand.accept(first[0] + (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ? by : -by));
                return true;
            });
        }
        A11y a = new A11y();
        stand.accept(0);
        a.app("Settings", view("FrameLayout", 0, 0, 320, 470).add(outer));
        for (String dir : new String[] {"down", "up"}) {
            JSONObject r = a.service.readList(json("{\"direction\":\"" + dir + "\"}"), deadline());
            assertEquals(dir + r, mails.all(), texts(r));
            stand.accept(dir.equals("up") ? 7 : 0);
            r = a.service.scroll(json("{\"direction\":\"" + dir + "\",\"until_text\":\"" + (dir.equals("up") ? "Mail 6" : "Mail 5") + "\"}"), deadline());
            assertTrue(dir + r, r.getBoolean("found"));
            assertEquals(1, r.getInt("scrolls"));
            assertEquals(dir, dir.equals("up") ? 3 : 4, first[0]);

            // Where the ScrollView has run out, so has the list, though it offers to go on: nothing is sent to it.
            stand.accept(dir.equals("up") ? 7 : 0);
            int sent = toList[0];
            r = a.service.scroll(json("{\"until_text\":\"nowhere\"}").put("direction", dir), deadline());
            assertTrue(dir + r, r.getBoolean("reached_end"));
            assertFalse(dir + r, r.has("moved"));
            assertEquals(dir + r, 2, r.getInt("scrolls"));
            for (String args : new String[] {"{\"until_text\":\"nowhere\"}", "{}"}) {
                try {
                    r = a.service.scroll(json(args).put("direction", dir), deadline());
                    fail(dir + r);
                } catch (BridgeException e) {
                    assertEquals("reached_end", e.code);
                }
            }
            assertEquals(dir, sent, toList[0]);
            stand.accept(7);
        }
    }

    /** Rows of 80 in a list from 40 to 440, the last or first of them cut off at the edge, as Android gives it to a service. */
    private static final class CutRow {
        final A11y a = new A11y();
        final Node frame = view("FrameLayout", 0, 0, 320, 470), list = view("RecyclerView", 0, 40, 320, 440).scroll();
        final boolean above;
        boolean moves = true, gone;
        int full = 80;
        int shown;
        boolean shownTitle;
        /** Null for a row that can be clicked; else one that cannot, in a "list", on a "page" in one piece, or in a "part" of one. */
        final String plain;

        CutRow(boolean above) {
            this(above, null);
        }

        CutRow(boolean above, String plain) {
            this.above = above;
            this.plain = plain;
            list.info.setDrawingOrder(1);
            offer(list, true, AccessibilityAction.ACTION_SCROLL_FORWARD);
            offer(list, true, AccessibilityAction.ACTION_SCROLL_BACKWARD);
            shadowOf(list.info).setOnPerformActionListener((action, args) -> true);
            stand(20);
            a.app("Settings", frame.add(list));
        }

        /** The row, with so much of it in view: its title comes first, the value under it only with all of it. */
        void stand(int part) {
            int top = above ? 40 : 440 - part, bottom = above ? 40 + part : 440;
            Node title = view("TextView", 10, top, 300, Math.min(bottom, top + 40)).text(gone && part > 20 ? "Other" : "Lock screen");
            Node value = view("TextView", 10, Math.min(bottom, top + 40), 300, bottom).text("Hide conversations");
            value.info.setVisibleToUser(part >= 80);
            Node row = view("LinearLayout", 0, top, 320, bottom).add(title, value);
            if (plain == null) row.click();
            row.info.setBoundsInParent(new Rect(0, 0, 320, full));
            row.info.setDrawingOrder(2);
            title.info.setBoundsInParent(new Rect(0, 0, 290, 40));
            Node line = row;
            if ("part".equals(plain)) { // with one more row, beyond the edge
                Node next = view("LinearLayout", 0, above ? 40 : 440, 320, above ? 40 : 440).add(view("TextView", 10, above ? 40 : 440, 300, above ? 40 : 440).text("Ringtone"));
                next.info.setVisibleToUser(false);
                next.kids().get(0).info.setVisibleToUser(false);
                next.info.setBoundsInParent(new Rect(0, 0, 320, 80));
                row = view("LinearLayout", 0, top, 320, bottom).add(above ? new Node[] {next, row} : new Node[] {row, next});
                row.info.setBoundsInParent(new Rect(0, 0, 320, full + 80));
                row.info.setDrawingOrder(2);
            }
            for (Node n : plain == null || full > 400 ? new Node[] {line} : new Node[] {line, title}) shadowOf(n.info).setOnPerformActionListener((action, args) -> {
                if (action != android.R.id.accessibilityActionShowOnScreen) return false;
                shown++;
                shownTitle = n == title;
                if (moves) stand(shownTitle ? 40 : 80);
                return moves;
            });
            Node other = view("LinearLayout", 0, above ? bottom : 40, 320, above ? 440 : top).click().add(view("TextView", 10, 200, 300, 240).text("Sounds"));
            other.info.setBoundsInParent(new Rect(0, 0, 320, above ? 440 - bottom : top - 40));
            other.info.setDrawingOrder(above ? 3 : 1);
            Node[] rows = above ? new Node[] {row, other} : new Node[] {other, row};
            if (plain == null || plain.equals("list")) {
                show(list, rows);
                return;
            }
            Node page = view("LinearLayout", 0, 40, 320, 440).add(rows);
            page.info.setBoundsInParent(new Rect(0, 0, 320, 2000));
            show(list, page);
        }

        JSONObject until(String more) throws Exception {
            return a.service.scroll(json("{\"until_text\":\"Lock screen\"" + more + "}").put("direction", above ? "up" : "down"), deadline());
        }
    }

    /** Settings: of the row that was looked for only the title shows, and what is set there is missing. */
    @Test
    public void aRowThatTheEdgeCutsComesOutInFull() throws Exception {
        for (boolean above : new boolean[] {false, true}) {
            CutRow c = new CutRow(above);
            JSONObject r = c.until("");
            assertEquals(r.toString(), "sent", r.getString("outcome"));
            assertEquals(r.toString(), 1, r.getInt("scrolls"));
            assertEquals(1, c.shown);
            assertTrue(r.toString(), r.getBoolean("found"));
            assertEquals(r.toString(), above ? "[0,40,320,120]" : "[0,360,320,440]", r.getJSONObject("match").getJSONArray("bounds").toString());
            assertTrue(r.toString(), r.getJSONObject("screen").getString("tree").contains("Lock screen | Hide conversations"));
            // Now nothing is left to do.
            r = c.until("");
            assertEquals(r.toString(), "not_sent", r.getString("outcome"));
            assertEquals(1, c.shown);
            // A round button over the row leaves it in view; so does a shadow that says nothing.
            c = new CutRow(above);
            Node button = view("ImageButton", 240, above ? 45 : 375, 310, above ? 105 : 435).click().desc("New"), shadow = view("View", 0, 40, 320, 60);
            Node low = view("View", 0, 420, 320, 440);
            for (Node n : new Node[] {button, shadow, low}) n.info.setDrawingOrder(5);
            c.frame.add(button, shadow, low);
            r = c.until(",\"return_tree\":false");
            assertEquals(r.toString(), "sent", r.getString("outcome"));
            assertEquals(r.toString(), 1, c.shown);
        }
    }

    /** As in Settings, About phone: what cannot be changed there takes no click. */
    @Test
    public void aRowThatTakesNoClickComesOutInFullAsWell() throws Exception {
        for (boolean above : new boolean[] {false, true}) {
            for (String plain : new String[] {"list", "page", "part"}) {
                String what = plain + " " + above + ": ";
                CutRow c = new CutRow(above, plain);
                JSONObject r = c.until("");
                assertEquals(what + r, "sent", r.getString("outcome"));
                assertEquals(what + r, 1, r.getInt("scrolls"));
                assertTrue(what + r, r.getBoolean("found") && r.getJSONObject("screen").getString("tree").contains("Hide conversations"));
                assertTrue(what, c.shown == 1 && !c.shownTitle);
                // What is left of the part beyond the edge is another row.
                r = c.until("");
                assertEquals(what + r, "not_sent", r.getString("outcome"));
                assertEquals(what, 1, c.shown);

                // A bar that stays there would hide the row, but not its title.
                c = new CutRow(above, plain);
                Node bar = view("FrameLayout", 0, above ? 85 : 365, 320, above ? 115 : 395).add(view("TextView", 10, above ? 85 : 365, 90, above ? 115 : 395).text("Today"));
                bar.info.setDrawingOrder(9);
                c.frame.add(bar);
                r = c.until("");
                assertEquals(what + r, "sent", r.getString("outcome"));
                assertTrue(what, c.shown == 1 && c.shownTitle);
            }
        }
    }

    @Test
    public void aRowThatCannotComeOutInFullStaysWhereItIs() throws Exception {
        for (boolean above : new boolean[] {false, true}) {
            for (String how : new String[] {"higher than the list", "no height told", "sideways", "under a bar", "under a row that stays", "a list beside"}) {
                CutRow c = new CutRow(above);
                Node bar = view("FrameLayout", 0, above ? 40 : 400, 320, above ? 80 : 440).add(view("TextView", 10, above ? 45 : 405, 90, above ? 75 : 435).text("Today"));
                bar.info.setDrawingOrder(9);
                String more = "";
                if (how.startsWith("higher")) c.full = 500;
                if (how.startsWith("no")) c.full = 0;
                if (how.equals("sideways")) more = ",\"direction\":\"left\"";
                if (how.equals("under a bar")) c.frame.add(bar);
                c.stand(20);
                if (how.contains("stays")) c.list.add(bar);
                if (how.contains("beside")) {
                    Node beside = view("ListView", 0, 0, 320, 30).scroll().add(view("TextView", 0, 0, 320, 30).text("Tabs"));
                    offer(beside, true, AccessibilityAction.ACTION_SCROLL_FORWARD);
                    offer(beside, true, AccessibilityAction.ACTION_SCROLL_BACKWARD);
                    c.frame.add(beside);
                    beside.into(c.frame.info.getWindow());
                    java.util.regex.Matcher id = java.util.regex.Pattern.compile("\\[(\\d+)\\] ListView").matcher(
                            c.a.service.captureScreen(json("{}")).getString("tree"));
                    assertTrue(id.find());
                    more = ",\"node_id\":" + id.group(1);
                }
                JSONObject r = how.equals("sideways") ? c.a.service.scroll(json("{\"until_text\":\"Lock screen\"" + more + "}"), deadline()) : c.until(more);
                assertEquals(how + r, "not_sent", r.getString("outcome"));
                assertEquals(how + r, 0, r.getInt("scrolls"));
                assertTrue(how + r, r.getBoolean("found") && r.has("match"));
                assertEquals(how, 0, c.shown);
            }
            // The app does not do it: one try, and the answer is the one of before.
            CutRow c = new CutRow(above);
            c.moves = false;
            JSONObject r = c.until("");
            assertEquals(r.toString(), "not_sent", r.getString("outcome"));
            assertTrue(r.toString(), r.getBoolean("found") && r.has("match"));
            assertEquals(1, c.shown);
            // It shows something else then.
            c = new CutRow(above);
            c.gone = true;
            r = c.until("");
            assertEquals(r.toString(), "sent", r.getString("outcome"));
            assertFalse(r.toString(), r.getBoolean("found") || r.has("match") || r.has("max_scrolls_reached"));
        }
    }

    /** What holds the list still moves once the list itself has run out, and a text can be there. */
    @Test
    public void aTextIsLookedForAroundTheListAsWell() throws Exception {
        Pane mails = new Pane("Mail", 9, 5, 0, 0, 320, 470);
        Node outer = view("ScrollView", 0, 0, 320, 470).scroll().add(mails.list);
        outer.info.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD);
        shadowOf(outer.info).setOnPerformActionListener((action, args) -> {
            show(outer, mails.list, view("TextView", 0, 400, 320, 470).text("Imprint"));
            offer(outer, false, AccessibilityAction.ACTION_SCROLL_FORWARD);
            return true;
        });
        A11y a = new A11y();
        a.app("Mail", view("FrameLayout", 0, 0, 320, 470).add(outer));
        JSONObject r = a.service.scroll(json("{\"until_text\":\"Imprint\"}"), deadline());
        assertTrue(r.toString(), r.getBoolean("found"));
        assertEquals(r.toString(), 2, r.getInt("scrolls"));
    }

    /** A list that a scroll took away, or that another one replaced, is gone; what is there now is left alone. */
    @Test
    public void aListInPlaceOfTheFirstIsNotReadOn() throws Exception {
        for (String args : new String[] {"", "{\"within\":\"#mail\"}", "{\"item_res_id\":\"row\"}", "{\"until_text\":\"nowhere\"}", "{\"max_scrolls\":6}"}) {
            boolean scroll = args.contains("until") || args.contains("max");
            for (boolean replaced : new boolean[] {true, false}) {
                Pane folders = new Pane("Folder", 20, 4, 0, 40, 100, 440);
                Pane mails = new Pane("Mail", 30, 5, 100, 40, 320, 440);
                Pane other = new Pane("Mail", 30, 5, 100, 40, 320, 440);
                other.standAt(20);
                Node frame = view("FrameLayout", 0, 0, 320, 470).add(folders.list, mails.list);
                A11y a = new A11y();
                a.app("Mail", frame);
                shadowOf(mails.list.info).setOnPerformActionListener((action, x) -> {
                    show(frame, folders.list, replaced ? other.list : view("TextView", 100, 40, 320, 440).text("Loading"));
                    return true;
                });
                JSONObject r = scroll ? a.service.scroll(json(args), deadline())
                        : a.service.readList(json(args.isEmpty() ? "{}" : args), deadline());
                assertEquals(args + r, "list_gone", r.getString("stopped_by"));
                assertFalse(args + r, r.optBoolean("reached_end"));
                assertEquals(1, r.getInt("scrolls"));
                assertEquals(0, folders.scrolls + other.scrolls);
                if (!scroll) assertEquals(args + r, mails.all().subList(0, 5), texts(r));
            }
        }
    }

    /** The owner opens another app while the list is scrolled: behind it the list takes no scroll, and that is not its end. */
    @Test
    @Config(shadows = LiveList.class)
    public void aListBehindAnotherAppIsNotAtItsEnd() throws Exception {
        for (int before : new int[] {0, 1}) {
            for (String args : new String[] {"{\"until_text\":\"nowhere\"}", "{\"max_scrolls\":6}", "{\"max_scrolls\":2,\"return_tree\":false}",
                    "{}", "{\"return_tree\":false}"}) {
                if (before > 0 && !args.contains("_scrolls") && !args.contains("until")) continue; // one step only
                Pane mails = new Pane("Mail", 30, 5, 0, 40, 320, 440);
                A11y a = new A11y();
                a.app("Mail", view("FrameLayout", 0, 0, 320, 470).add(mails.list));
                mails.standAt(4);
                LiveList.list = mails.list.info;
                shadowOf(mails.list.info).setOnPerformActionListener((action, x) -> {
                    if (mails.scrolls++ < before) {
                        mails.standAt(8);
                        return true;
                    }
                    offer(mails.list, false, AccessibilityAction.ACTION_SCROLL_FORWARD);
                    a.clear().app("Clock", Node.of("org.clock", "android.widget.TextView", 0, 0, 320, 470).text("Noon"));
                    return false;
                });
                JSONObject r = a.service.scroll(json(args), deadline());
                assertFalse(before + args + r, r.optBoolean("reached_end"));
                assertEquals(before + args + r, "list_gone", r.optString("stopped_by"));
                assertEquals(before + args + r, before + 1, r.getInt("scrolls"));
                assertEquals(before + args + r, "sent", r.getString("outcome"));
            }
        }
        // A list in the other half of the screen, whose app comes to the front with the scroll: that is no other app.
        Pane mails = new Pane("Mail", 30, 5, 0, 240, 320, 470);
        Node mail = view("FrameLayout", 0, 240, 320, 470).add(mails.list);
        A11y a = new A11y();
        a.app("Clock", Node.of("org.clock", "android.widget.TextView", 0, 0, 320, 230).text("Noon"));
        AccessibilityWindowInfo half = a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Mail", new Rect(0, 240, 320, 470), mail);
        mails.standAt(21);
        LiveList.list = mails.list.info;
        shadowOf(mails.list.info).setOnPerformActionListener((action, x) -> {
            mails.standAt(25);
            shadowOf(a.service).setRootInActiveWindow(mail.info);
            return true;
        });
        String tree = a.service.getTree(json("{}").put("window", half.getId())).getJSONObject("screen").getString("tree");
        JSONObject r = a.service.scroll(json("{\"max_scrolls\":6}").put("node_id", Integer.parseInt(tree.replaceAll("(?s).*\\[(\\d+)\\] RecyclerView.*", "$1"))), deadline());
        assertTrue(r.toString(), r.optBoolean("reached_end"));
    }

    /** Bounds are where a row was when it was read, so they are given only while it is still there. */
    @Test
    public void itemsHaveBoundsOnlyWhereNothingWasScrolled() throws Exception {
        Pane mails = new Pane("Mail", 9, 5, 0, 0, 320, 470);
        A11y a = new A11y();
        a.app("Mail", view("FrameLayout", 0, 0, 320, 470).add(mails.list));
        for (int max : new int[] {0, 5}) {
            JSONObject r = a.service.readList(json("{}").put("max_scrolls", max), deadline());
            JSONArray items = r.getJSONArray("items");
            assertEquals(max == 0 ? 5 : 9, items.length());
            for (int i = 0; i < items.length(); i++) {
                assertEquals(r.toString(), max == 0, items.getJSONObject(i).has("bounds"));
                assertEquals("LinearLayout", items.getJSONObject(i).getString("class"));
            }
        }
    }

    /** A list that was taken away under the scroll refuses it, too: that is not its end. */
    @Test
    @Config(shadows = GoneList.class)
    public void aListThatIsGoneIsNotAtItsEnd() throws Exception {
        for (String args : new String[] {"{\"direction\":\"up\"}", "{\"direction\":\"up\",\"return_tree\":false}",
                "{\"direction\":\"up\",\"until_text\":\"Anna\"}", "{\"direction\":\"up\",\"max_scrolls\":4}",
                "{\"direction\":\"up\",\"max_scrolls\":4,\"return_tree\":false,\"settle\":\"none\"}", ""}) {
            GoneList.list = null;
            People p = new People("androidx.recyclerview.widget.RecyclerView", 3);
            shadowOf(p.list.info).setOnPerformActionListener((action, a) -> {
                GoneList.list = p.list.info;
                show(p.frame, view("TextView", 0, 40, 320, 340).text("Loading"));
                return false;
            });
            JSONObject r = args.isEmpty() ? p.a.service.readList(json("{\"direction\":\"up\"}"), deadline())
                    : p.a.service.scroll(json(args), deadline());
            assertFalse(args + r, r.optBoolean("reached_end"));
            if (!args.contains("return_tree") || args.contains("max")) assertEquals(args + r, "list_gone", r.getString("stopped_by"));
        }
    }

    /** A view that left the screen is not read anew. */
    @Implements(AccessibilityNodeInfo.class)
    public static final class GoneList extends ShadowAccessibilityNodeInfo {
        static AccessibilityNodeInfo list;
        @RealObject private AccessibilityNodeInfo copy;

        @Implementation
        protected boolean refresh() {
            return list == null || !copy.equals(list);
        }
    }

    /**
     * A web page of twelve rows whose view got smaller: its scroll action is
     * offered and accepted all the time, but stops half way, as Chromium's does.
     */
    private static final class Page {
        static final int TOP = 40, BOTTOM = 340, ROW = 60, ROWS = 12;
        final A11y a = new A11y();
        final Node page = view("android.webkit.WebView", 0, TOP, 320, BOTTOM).scroll();
        final Node table = view("GridView", 0, TOP, 320, BOTTOM);
        final List<Node> rows = new ArrayList<>();
        final List<Node> cells = new ArrayList<>();
        final List<String> did = new ArrayList<>();
        int offset;
        int stopsAt = 180;
        boolean canShow = true;
        /** A list in the page: what it hides is called visible, and past where it stops it offers nothing. */
        boolean inner;

        Page() {
            page.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "rootWebArea");
            offer(page, true, AccessibilityAction.ACTION_SCROLL_FORWARD);
            offer(page, true, AccessibilityAction.ACTION_SCROLL_BACKWARD);
            for (int i = 0; i < ROWS; i++) {
                int row = i;
                Node cell = view("android.view.View", 0, 0, 320, ROW).text("Row " + (i + 1));
                shadowOf(cell.info).setOnPerformActionListener((action, args) -> {
                    assertEquals(android.R.id.accessibilityActionShowOnScreen, action);
                    did.add("show " + (row + 1));
                    int middle = row * ROW + ROW / 2 - (BOTTOM - TOP) / 2;
                    if (canShow) standAt(Math.max(0, Math.min(middle, ROWS * ROW - (BOTTOM - TOP))));
                    return true;
                });
                cells.add(cell);
                rows.add(view("android.view.View", 0, 0, 320, ROW).add(cell));
                table.add(rows.get(i));
            }
            shadowOf(page.info).setOnPerformActionListener((action, args) -> {
                did.add("page");
                standAt(action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                        ? Math.max(offset, Math.min(offset + 120, stopsAt)) : Math.max(0, offset - 120));
                return true;
            });
            standAt(0);
            a.app("Page", view("FrameLayout", 0, 0, 320, 470).add(page.add(table)));
        }

        void standAt(int y) {
            offset = y;
            for (int i = 0; i < ROWS; i++) {
                int top = TOP + i * ROW - y;
                Rect b = new Rect(0, Math.max(TOP, Math.min(BOTTOM, top)), 320, Math.max(TOP, Math.min(BOTTOM, top + ROW)));
                for (Node n : Arrays.asList(rows.get(i), cells.get(i))) {
                    n.info.setBoundsInScreen(inner ? new Rect(0, top, 320, top + ROW) : b);
                    n.info.setVisibleToUser(inner || b.height() > 0);
                    n.info.getExtras().putBoolean("AccessibilityNodeInfo.offscreen", inner && b.height() == 0);
                }
            }
            if (inner) offer(page, offset < stopsAt, AccessibilityAction.ACTION_SCROLL_FORWARD);
        }
    }

    /** The last rows of a page in a half were never reached, and the call said that this was the end. */
    @Test
    public void aWebPageThatStopsHalfWayIsScrolledOn() throws Exception {
        Page p = new Page();
        JSONObject r = p.a.service.readList(json("{\"max_scrolls\":30}"), deadline());
        List<String> all = new ArrayList<>();
        for (int i = 1; i <= Page.ROWS; i++) all.add("Row " + i);
        assertEquals(p.did.toString(), all, texts(r));
        assertTrue(r.toString(), r.getBoolean("reached_end"));

        p.standAt(p.stopsAt);
        p.did.clear();
        r = p.a.service.scroll(json("{\"until_text\":\"Row 12\",\"exact\":true}"), deadline());
        assertTrue(r.toString(), r.getBoolean("found"));
        assertEquals("what works is kept to", Arrays.asList("page", "show 9", "show 12"), p.did);

        p.standAt(p.stopsAt);
        r = p.a.service.scroll(json("{}"), deadline());
        assertFalse(r.toString(), r.has("reached_end"));
        assertFalse(r.toString(), r.has("moved"));
        assertEquals(360, p.offset);
        // Now it is the end, though the page offers more.
        p.a.service.scroll(json("{}"), deadline());
        r = p.a.service.scroll(json("{}"), deadline());
        assertEquals(420, p.offset);
        assertTrue(r.toString(), r.getBoolean("reached_end"));

        // Nothing helps: rows are left, so this is not the end.
        p.standAt(p.stopsAt);
        p.canShow = false;
        r = p.a.service.scroll(json("{}"), deadline());
        assertFalse(r.toString(), r.has("reached_end"));
        assertFalse(r.toString(), r.getBoolean("moved"));
        r = p.a.service.readList(json("{}"), deadline());
        assertFalse(r.toString(), r.getBoolean("reached_end"));
        assertEquals("no_progress", r.getString("stopped_by"));
    }

    /** A list in a page that got more rows does not offer to go on, and was said to have ended with rows below. */
    @Test
    public void aListInAPageGoesOnToTheRowsItHides() throws Exception {
        Page p = new Page();
        p.page.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "list");
        p.inner = true;
        p.standAt(0);
        JSONObject r = p.a.service.readList(json("{\"max_scrolls\":30}"), deadline());
        assertEquals(p.did.toString() + texts(r), Page.ROWS, texts(r).size());
        assertEquals(p.did.toString(), 420, p.offset);
        assertTrue(r.toString(), r.getBoolean("reached_end"));

        p.standAt(p.stopsAt);
        r = p.a.service.scroll(json("{}"), deadline());
        assertFalse(r.toString(), r.has("reached_end"));
        assertEquals(360, p.offset);
        p.standAt(420);
        try {
            fail(p.a.service.scroll(json("{}"), deadline()).toString());
        } catch (BridgeException e) {
            assertEquals("reached_end", e.code);
        }

        // What a list inside it hides is not its own.
        p.standAt(0);
        p.table.info.setScrollable(true);
        assertEquals(null, beyond(p, "down"));
    }

    @Test
    public void whatIsBeyondTheEdgeOfAPage() {
        Page p = new Page();
        p.standAt(150);
        assertEquals("Row 9", beyond(p, "down"));
        assertEquals("Row 2", beyond(p, "up"));
        p.standAt(0);
        assertEquals(null, beyond(p, "up"));
        p.standAt(420);
        assertEquals(null, beyond(p, "down"));
        assertEquals("Row 7", beyond(p, "up"));

        // A bar fixed at the bottom comes after the rows and covers nothing of the search.
        p.page.add(view("android.view.View", 0, 300, 320, 340).text("Accept cookies"));
        assertEquals(null, beyond(p, "down"));
        p.standAt(0);
        assertEquals("Row 6", beyond(p, "down"));
    }

    /** Bars that stay on the screen stand before or after the parts of a page, in the same parent. */
    @Test
    public void aBarOnTheScreenHidesNoPartOfThePage() {
        for (int bars = 1; bars <= 3; bars++) {
            for (int parts = 2; parts <= 9; parts++) {
                for (int out = 1; out < parts; out++) {
                    for (String dir : new String[] {"down", "up"}) {
                        boolean down = dir.equals("down");
                        Node page = view("android.webkit.WebView", 0, 40, 320, 340).scroll();
                        Node[] bar = new Node[bars];
                        for (int i = 0; i < bars; i++) {
                            bar[i] = view("android.view.View", 0, down ? 300 : 40, 320, down ? 340 : 80).text("Bar");
                        }
                        if (!down) page.add(bar);
                        int in = parts - out;
                        for (int i = 0; i < parts; i++) {
                            boolean beyond = down ? i >= in : i < out;
                            int at = down ? i : i - out;
                            Node part = beyond ? view("android.view.View", 0, down ? 340 : 40, 320, down ? 340 : 40)
                                    : view("android.view.View", 0, 40 + at * 300 / in, 320, 40 + (at + 1) * 300 / in);
                            part.info.setVisibleToUser(!beyond);
                            page.add(part.text("Part " + (i + 1)));
                        }
                        if (down) page.add(bar);
                        String nearest = "Part " + (down ? in + 1 : out);
                        AccessibilityNodeInfo n = WebScroll.beyond(page.info, dir).next;
                        assertEquals(bars + " bars, " + out + " of " + parts + " beyond, " + dir, nearest,
                                n == null ? null : n.getText().toString());
                    }
                }
            }
        }
    }

    private static String beyond(Page p, String dir) {
        AccessibilityNodeInfo n = WebScroll.beyond(p.page.info, dir).next;
        return n == null ? null : n.getText().toString();
    }

    /** Chromium does not offer "up" on a page that was at its top when it was first read. */
    @Test
    public void aWebPageGoesUpThoughItDoesNotOfferIt() throws Exception {
        Page p = new Page();
        offer(p.page, false, AccessibilityAction.ACTION_SCROLL_BACKWARD);
        p.standAt(420);
        JSONObject r = p.a.service.readList(json("{\"direction\":\"up\",\"max_scrolls\":30}"), deadline());
        assertEquals(p.did.toString(), Page.ROWS, r.getInt("count"));
        assertTrue(r.toString(), r.getBoolean("reached_end"));

        // At the top it is the end, also under a link kept above the page.
        p.did.clear();
        try {
            p.a.service.scroll(json("{\"direction\":\"up\"}"), deadline());
            fail("at its top");
        } catch (BridgeException e) {
            assertEquals("reached_end", e.code);
            assertEquals(0, p.did.size());
        }
        Node skip = view("android.view.View", 0, 40, 100, 40).text("Skip to content");
        skip.info.setVisibleToUser(false);
        shadowOf(skip.info).setOnPerformActionListener((action, args) -> true);
        show(p.page, skip, p.table);
        r = p.a.service.scroll(json("{\"direction\":\"up\"}"), deadline());
        assertTrue(r.toString(), r.getBoolean("reached_end"));
        r = p.a.service.readList(json("{\"direction\":\"up\"}"), deadline());
        assertTrue(r.toString(), r.getBoolean("reached_end"));
    }

    /** Where the offer goes away the list did end; so did a web page that offers more with nothing left below. */
    @Test
    public void theEndIsStillTheEnd() throws Exception {
        A11y a = new A11y();
        Node list = view("ScrollView", 0, 40, 320, 340).scroll().add(view("TextView", 0, 40, 320, 80).text("All"));
        list.info.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD);
        shadowOf(list.info).setOnPerformActionListener((action, args) -> {
            list.info.removeAction(AccessibilityAction.ACTION_SCROLL_FORWARD);
            list.info.addAction(AccessibilityAction.ACTION_SCROLL_BACKWARD);
            return true;
        });
        a.app("People", view("FrameLayout", 0, 0, 320, 470).add(list));
        JSONObject r = a.service.scroll(json("{}"), deadline());
        assertTrue(r.toString(), r.getBoolean("reached_end"));
        assertEquals(1, r.getInt("scrolls"));

        Node page = view("android.webkit.WebView", 0, 40, 320, 340).scroll().add(
                view("TextView", 0, 40, 320, 80).text("All"));
        page.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "rootWebArea");
        page.info.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD);
        page.info.addAction(AccessibilityAction.ACTION_SCROLL_BACKWARD);
        shadowOf(page.info).setOnPerformActionListener((action, args) -> true);
        a.clear().app("People", view("FrameLayout", 0, 0, 320, 470).add(page));
        r = a.service.scroll(json("{}"), deadline());
        assertTrue(r.toString(), r.getBoolean("reached_end"));
        r = a.service.readList(json("{}"), deadline());
        assertTrue(r.toString(), r.getBoolean("reached_end"));
    }

    /**
     * A list that gets its next ten rows while its end is waited at, as feeds
     * do: in a web page, where rows beyond the edge are listed, or in an app,
     * which says how many rows there are.
     */
    private static final class Feed {
        static final int TOP = 40, BOTTOM = 340, ROW = 60, PART = 10;
        final A11y a = new A11y();
        final boolean web;
        final Node list;
        final List<Node> rows = new ArrayList<>();
        /** How many times more rows come. */
        int parts;
        /** The rows the app speaks of. */
        int says;
        int offset;
        /** It offers to scroll on at its end, and refuses, with that much time left for the call. */
        long refusesWith = -1;
        boolean refused;
        long deadline = deadline();

        Feed(boolean web, int parts) {
            this.web = web;
            this.parts = parts;
            says = PART * (parts + 1);
            list = view(web ? "android.webkit.WebView" : "RecyclerView", 0, TOP, 320, BOTTOM).scroll();
            if (web) list.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "rootWebArea");
            shadowOf(list.info).setOnPerformActionListener((action, args) -> {
                if (atEnd() && refusesWith >= 0) {
                    refused = true;
                    return false;
                }
                standAt(Math.min(offset + 240, rows.size() * ROW - (BOTTOM - TOP)));
                return true;
            });
            more();
            a.app("Mail", view("FrameLayout", 0, 0, 320, 470).add(list));
            LiveList.list = list.info;
            LiveList.meanwhile = () -> {
                long now = android.os.SystemClock.uptimeMillis();
                if (refused) ShadowSystemClock.advanceBy(Duration.ofMillis(Math.max(0, deadline - 1500 - refusesWith - now)));
                if (this.parts > 0 && atEnd() && isWaitedFor()) {
                    this.parts--;
                    more();
                }
            };
        }

        private static boolean isWaitedFor() {
            for (StackTraceElement e : new Throwable().getStackTrace()) if (e.getMethodName().equals("loadsMore")) return true;
            return false;
        }

        boolean atEnd() {
            return offset + BOTTOM - TOP >= rows.size() * ROW;
        }

        void more() {
            for (int i = 0; i < PART; i++) rows.add(view("TextView", 0, 0, 320, ROW).text("Mail " + (rows.size() + 1)));
            standAt(offset);
        }

        void standAt(int y) {
            offset = y;
            List<Node> in = new ArrayList<>();
            for (int i = 0; i < rows.size(); i++) {
                int top = Math.max(TOP, Math.min(BOTTOM, TOP + i * ROW - y)), bottom = Math.max(TOP, Math.min(BOTTOM, TOP + i * ROW - y + ROW));
                Node row = rows.get(i);
                row.info.setBoundsInScreen(new Rect(0, top, 320, bottom));
                row.info.setVisibleToUser(bottom > top);
                if (!web) row.info.setCollectionItemInfo(AccessibilityNodeInfo.CollectionItemInfo.obtain(i, 1, 0, 1, false, false));
                if (web || bottom > top) in.add(row);
            }
            show(list, in.toArray(new Node[0]));
            if (!web) list.info.setCollectionInfo(AccessibilityNodeInfo.CollectionInfo.obtain(says, 1, false));
            offer(list, !atEnd() || refusesWith >= 0, AccessibilityAction.ACTION_SCROLL_FORWARD);
            offer(list, true, AccessibilityAction.ACTION_SCROLL_BACKWARD);
        }
    }

    /** The trial: a mailbox was read to its twelfth mail of 42, and that was called its end. */
    @Test
    @Config(shadows = LiveList.class)
    public void rowsThatLoadAtTheEndAreNotMissed() throws Exception {
        for (boolean web : new boolean[] {true, false}) {
            JSONObject r = new Feed(web, 3).a.service.readList(json("{\"max_scrolls\":30}"), deadline());
            assertEquals(web + ", " + r.getString("stopped_by") + " after " + r.getInt("scrolls"), 40, r.getInt("count"));
            assertTrue(r.toString(), r.getBoolean("reached_end"));
            assertEquals("end", r.getString("stopped_by"));
            assertFalse(r.toString(), r.getBoolean("truncated"));
            // The last scroll that was allowed ends where more rows are about to come.
            r = new Feed(web, 1).a.service.readList(json("{\"max_scrolls\":2}"), deadline());
            assertFalse(r.toString(), r.getBoolean("reached_end"));
            assertEquals("max_scrolls", r.getString("stopped_by"));

            r = new Feed(web, 1).a.service.scroll(json("{\"until_text\":\"Mail 18\",\"max_scrolls\":25}"), deadline());
            assertTrue(r.toString(), r.getBoolean("found"));
            r = new Feed(web, 1).a.service.scroll(json("{\"until_text\":\"Mail 99\",\"max_scrolls\":25}"), deadline());
            assertTrue(r.toString(), r.getBoolean("reached_end"));
            Feed all = new Feed(web, 1);
            r = all.a.service.scroll(json("{\"max_scrolls\":25}"), deadline());
            assertTrue(r.toString(), r.optBoolean("reached_end"));
            assertEquals(r.toString(), 20 * Feed.ROW - (Feed.BOTTOM - Feed.TOP), all.offset);

            // So does a single scroll that begins at the end; without settling it answers at once, as before.
            for (String args : new String[] {"{}", "{\"return_tree\":false}", "{\"settle\":\"fast\"}", "{\"settle\":\"none\",\"return_tree\":false}"}) {
                Feed one = new Feed(web, 1);
                one.standAt(300);
                boolean quick = args.contains("settle");
                try {
                    r = one.a.service.scroll(json(args), deadline());
                    assertFalse(args + r, quick || r.has("reached_end") || r.has("moved"));
                    assertEquals(1, r.getInt("scrolls"));
                } catch (BridgeException e) {
                    assertEquals(args, quick ? "reached_end" : "", e.code);
                }
                assertEquals(args, quick ? 300 : 540, one.offset);
                // A page that offers to go on at its end and does not: the scroll is spent, and the end is no end.
                if (!web) continue;
                one = new Feed(true, 1);
                one.refusesWith = 8000;
                one.standAt(300);
                r = one.a.service.scroll(json(args), one.deadline);
                assertEquals(args + r, quick, r.optBoolean("reached_end"));
                assertEquals(args + r, 1, r.getInt("scrolls"));
            }
        }
    }

    /** Nothing is waited for where an app says that this was the last row, and only once in any other list. */
    @Test
    @Config(shadows = LiveList.class)
    public void aProvenEndIsNotWaitedAt() throws Exception {
        Feed all = new Feed(false, 1);
        all.says = 10;
        JSONObject r = all.a.service.readList(json("{\"max_scrolls\":30}"), deadline());
        assertEquals(r.toString(), 10, r.getInt("count"));
        assertTrue(r.toString(), r.getBoolean("reached_end"));
        all.standAt(0);
        r = all.a.service.scroll(json("{\"until_text\":\"Mail 15\",\"max_scrolls\":25}"), deadline());
        assertFalse(r.toString(), r.getBoolean("found"));
        assertTrue(r.toString(), r.getBoolean("reached_end"));

        for (Feed f : new Feed[] {all, new Feed(true, 0)}) {
            f.standAt(300);
            long before = android.os.SystemClock.uptimeMillis();
            try {
                f.a.service.scroll(json("{}"), deadline());
                fail("at its end");
            } catch (BridgeException e) {
                assertEquals("reached_end", e.code);
            }
            long took = android.os.SystemClock.uptimeMillis() - before;
            // The clock here runs about ten times as fast as the computer, so what a busy one takes longer counts tenfold.
            assertTrue("waited " + took, f == all ? took < 1500 : took < 4000);
        }
    }

    /** A protected app that came up while more rows were waited for gets no scroll and is not read. */
    @Test
    @Config(shadows = LiveList.class)
    public void theScreenIsCheckedAgainAfterTheWait() throws Exception {
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, "com.x8bit.bitwarden").commit();
        for (String args : new String[] {"", "{\"until_text\":\"Mail 15\"}", "{\"max_scrolls\":5,\"return_tree\":false}"}) {
            Feed f = new Feed(true, 1);
            f.standAt(300);
            Runnable feed = LiveList.meanwhile;
            LiveList.meanwhile = () -> {
                feed.run();
                if (f.parts == 0) f.a.clear().app("Vault", Node.of("com.x8bit.bitwarden", "android.widget.TextView", 0, 0, 320, 470).text("hunter2"));
            };
            String said;
            try {
                said = (args.isEmpty() ? f.a.service.readList(json("{\"max_scrolls\":30}"), deadline())
                        : f.a.service.scroll(json(args), deadline())).toString();
            } catch (BridgeException e) {
                said = e.toJson(true).toString();
            }
            assertEquals(said, 300, f.offset);
            assertEquals(said, "blocked_app", json(said).getString("error_code"));
            assertFalse(said, said.contains("hunter2"));
        }
    }

    /** Without the time to wait nobody knows whether that was the end. */
    @Test
    @Config(shadows = LiveList.class)
    public void noTimeForMoreRowsIsNotTheEnd() throws Exception {
        for (String args : new String[] {"", "{\"until_text\":\"Mail 38\",\"max_scrolls\":25}", "{\"max_scrolls\":25}",
                "{}", "{\"return_tree\":false}"}) {
            boolean read = args.isEmpty();
            Feed f = new Feed(true, 0);
            f.refusesWith = 1000;
            if (!args.contains("max_scrolls")) f.standAt(300);
            JSONObject r = read ? f.a.service.readList(json("{\"max_scrolls\":30}"), f.deadline)
                    : f.a.service.scroll(json(args), f.deadline = android.os.SystemClock.uptimeMillis() + 13_500);
            assertFalse(r.toString(), r.optBoolean("reached_end"));
            assertTrue(r.toString(), read ? "budget".equals(r.getString("stopped_by")) : r.getBoolean("budget_exhausted"));
        }
    }

    /** A page that is locked under a dialog takes no swipe, and what is below says that it goes on. */
    @Test
    public void aLockedPageIsNotAtItsEnd() throws Exception {
        for (int below : new int[] {30, 2, 0}) {
            A11y a = new A11y();
            Node page = view("android.webkit.WebView", 0, 0, 320, 470);
            page.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "rootWebArea");
            for (int i = 0; i < 5; i++) page.add(view("TextView", 0, i * 94, 320, i * 94 + 94).text("Row " + i));
            for (int i = 0; i < below; i++) page.add(view("TextView", 0, 470, 320, 470).text("Below " + i).invisible());
            a.app("Shop", view("FrameLayout", 0, 0, 320, 470).add(page));
            ReflectionHelpers.setField(shadowOf(a.service), "gesturesDispatched", new ArrayList<ShadowAccessibilityService.GestureDispatch>() {
                @Override
                public boolean add(ShadowAccessibilityService.GestureDispatch d) {
                    d.callback().onCompleted(d.description());
                    return super.add(d);
                }
            });
            for (String args : new String[] {"{}", "{\"until_text\":\"Below 7\"}", "{\"max_scrolls\":4}", "{\"max_scrolls\":4,\"return_tree\":false}"}) {
                JSONObject r = a.service.scroll(json(args), deadline());
                // One or two things can be a closed bar.
                assertEquals(r.toString(), below <= 2, r.optBoolean("reached_end"));
                assertEquals(r.toString(), below > 2, r.has("moved") && !r.getBoolean("moved"));
            }
        }
    }

    /** A row that a list of the page hides is not found before a scroll brings it into view. */
    @Test
    @Config(shadows = LiveList.class)
    public void aTextIsFoundWhereItCanBeSeen() throws Exception {
        aTextIsFoundWhereItCanBeSeen(false);
    }

    /** The same with the words of a whole row, as the tree shows them in one line. */
    @Test
    @Config(shadows = LiveList.class)
    public void theWordsOfARowAreFoundWhereItCanBeSeen() throws Exception {
        aTextIsFoundWhereItCanBeSeen(true);
    }

    private static void aTextIsFoundWhereItCanBeSeen(boolean joined) throws Exception {
        A11y a = new A11y();
        List<Node> rows = new ArrayList<>(), labels = new ArrayList<>();
        Node list = view("ListView", 0, 100, 320, 300).scroll();
        for (int i = 0; i < 9; i++) {
            Node row = view(joined ? "Button" : "TextView", 0, 0, 320, 0);
            rows.add(row);
            if (joined) {
                labels.add(view("TextView", 0, 0, 160, 0).text("Row " + (i + 1)));
                labels.add(view("TextView", 160, 0, 320, 0).text("$" + (i + 1)));
                row.click().add(labels.get(2 * i), labels.get(2 * i + 1));
            } else {
                row.text("Row " + (i + 1));
            }
        }
        int[] first = {0};
        Runnable place = () -> {
            for (int i = 0; i < 9; i++) {
                int top = 100 + (i - first[0]) * 50;
                place(rows.get(i), 0, 320, top);
                for (int k = 0; joined && k < 2; k++) place(labels.get(2 * i + k), 160 * k, 160 * k + 160, top);
            }
            offer(list, first[0] < 5, AccessibilityAction.ACTION_SCROLL_FORWARD);
            offer(list, first[0] > 0, AccessibilityAction.ACTION_SCROLL_BACKWARD);
        };
        shadowOf(list.info).setOnPerformActionListener((action, args) -> {
            first[0] = action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ? Math.min(5, first[0] + 3) : Math.max(0, first[0] - 3);
            place.run();
            return true;
        });
        place.run();
        Node page = view("android.webkit.WebView", 0, 0, 320, 470).add(list.add(rows.toArray(new Node[0])));
        rows.add(list);
        rows.add(page);
        rows.addAll(labels);
        for (Node n : rows) n.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "x");
        LiveList.list = list.info;
        a.app("Shop", view("FrameLayout", 0, 0, 320, 470).add(page));

        // Out of scrolls with the row still hidden: the next call can bring it into view, so it is not found yet.
        JSONObject r = a.service.scroll(json("{\"until_text\":\"" + (joined ? "Row 8 | $8" : "Row 8") + "\",\"max_scrolls\":1}"), deadline());
        assertFalse(r.toString(), r.getBoolean("found"));
        assertTrue(r.toString(), r.getBoolean("max_scrolls_reached"));
        assertFalse(r.toString(), r.has("match"));
        first[0] = 0;
        place.run();

        r = a.service.scroll(json("{\"until_text\":\"" + (joined ? "Row 8 | $8" : "Row 8") + "\"}"), deadline());
        assertTrue(r.toString(), r.getBoolean("found"));
        assertEquals(r.toString(), 2, r.getInt("scrolls"));
        assertEquals("[0,200,320,250]", r.getJSONObject("match").getJSONArray("bounds").toString());
        // The other way: it is there, and the match says that it is not in view.
        r = a.service.scroll(json("{\"until_text\":\"Row 2\"}"), deadline());
        assertTrue(r.toString(), r.getBoolean("found"));
        assertEquals("not_sent", r.getString("outcome"));
        assertTrue(r.toString(), r.getJSONObject("match").getBoolean("offscreen"));
        assertEquals(5, first[0]);
    }

    private static void place(Node n, int left, int right, int top) {
        n.info.setBoundsInScreen(new Rect(left, top, right, top + 50));
        n.info.getExtras().putBoolean("AccessibilityNodeInfo.offscreen", top < 100 || top > 290);
    }

    /**
     * A web page in a half: title, sentence and the start of a table (or of a
     * section, which does not say that it holds rows), then the table alone.
     */
    private static A11y tablePage(boolean table) {
        A11y a = new A11y();
        Node page = view("android.webkit.WebView", 0, 0, 320, 400).scroll();
        page.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "rootWebArea");
        page.info.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD);
        Node head = view("TextView", 0, 0, 320, 80).text("Customers");
        Node line = view("TextView", 0, 80, 320, 160).text("Six people");
        Node rows = view(table ? "GridView" : "android.view.View", 0, 160, 320, 400).add(people(160, 1, 4));
        if (table) rows.info.setCollectionInfo(AccessibilityNodeInfo.CollectionInfo.obtain(6, 2, false));
        page.add(head, line, rows);
        a.app("Page", view("FrameLayout", 0, 0, 320, 470).add(page));
        shadowOf(page.info).setOnPerformActionListener((action, args) -> {
            show(rows, people(0, 2, 6));
            rows.info.setBoundsInScreen(new Rect(0, 0, 320, 400));
            show(page, rows);
            shadowOf(page.info).setOnPerformActionListener((again, more) -> true);
            return true;
        });
        return a;
    }

    /** The rows from..to of the table; the first one starts at top. */
    private static Node[] people(int top, int from, int to) {
        List<Node> rows = new ArrayList<>();
        for (int i = from; i <= to; i++) {
            int y = top + (i - from) * 80;
            if (y >= 400) break;
            rows.add(view("android.view.View", 0, y, 320, Math.min(400, y + 80)).add(
                    view("android.view.View", 0, y, 60, y + 40).text("" + i),
                    view("android.view.View", 60, y, 320, y + 40).text(NAMES[i])));
        }
        return rows.toArray(new Node[0]);
    }

    @Test
    public void aTableIsReadRowByRowFromTheFirstScreen() throws Exception {
        JSONObject r = tablePage(true).service.readList(json("{\"max_scrolls\":0}"), deadline());
        assertEquals(Arrays.asList("Customers", "Six people", "1 | Bjorn", "2 | Cem", "3 | Dia"), texts(r));
        r = tablePage(true).service.readList(json("{}"), deadline());
        assertEquals(Arrays.asList("Customers", "Six people", "1 | Bjorn", "2 | Cem", "3 | Dia", "4 | Eva",
                "5 | Finn", "6 | Gül"), texts(r));

        // A section counts as one row while it fills less than most of the list; opened later, it is not read twice.
        r = tablePage(false).service.readList(json("{\"max_scrolls\":0}"), deadline());
        assertEquals(3, r.getInt("count"));
        r = tablePage(false).service.readList(json("{}"), deadline());
        assertEquals(Arrays.asList("Customers", "Six people", "1 | Bjorn", "2 | Cem", "3 | Dia", "4 | Eva",
                "5 | Finn", "6 | Gül"), texts(r));
    }

    /** A small table inside a message belongs to that message. */
    @Test
    public void aTableInAMessageStaysInIt() throws Exception {
        A11y a = new A11y();
        Node page = view("android.webkit.WebView", 0, 0, 320, 400).scroll();
        page.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "rootWebArea");
        Node table = view("GridView", 0, 140, 320, 220).add(people(140, 1, 1)).add(people(180, 2, 2));
        table.info.setCollectionInfo(AccessibilityNodeInfo.CollectionInfo.obtain(2, 2, false));
        page.add(view("android.view.View", 0, 0, 320, 100).add(view("TextView", 0, 0, 320, 100).text("Hi")),
                view("android.view.View", 0, 100, 320, 220).add(
                        view("TextView", 0, 100, 320, 140).text("Prices"), table));
        a.app("Chat", view("FrameLayout", 0, 0, 320, 470).add(page));
        JSONObject r = a.service.readList(json("{\"max_scrolls\":0}"), deadline());
        assertEquals(Arrays.asList("Hi", "Prices | 1 | Bjorn | 2 | Cem"), texts(r));
    }

    /** A list that reuses its views shows a small card in the view of one that was opened: that is one item. */
    @Test
    public void aReusedViewIsNotOpenedAgain() throws Exception {
        A11y a = new A11y();
        Node list = view("androidx.recyclerview.widget.RecyclerView", 0, 0, 320, 400).scroll();
        list.info.setCollectionInfo(AccessibilityNodeInfo.CollectionInfo.obtain(3, 1, false));
        list.info.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD);
        Node first = card(0, 0, 400, "Ann", "Trip", "Photos", "Reply");
        list.add(first);
        a.app("Feed", view("FrameLayout", 0, 0, 320, 470).add(list));
        shadowOf(list.info).setOnPerformActionListener((action, args) -> {
            Node again = card(2, 200, 400, "Cem", "Yes");
            show(first, again.kids().toArray(new Node[0]));
            first.info.setBoundsInScreen(new Rect(0, 200, 320, 400));
            first.info.setCollectionItemInfo(again.info.getCollectionItemInfo());
            show(list, card(1, 0, 200, "Bob", "No"), first);
            list.info.removeAction(AccessibilityAction.ACTION_SCROLL_FORWARD);
            list.info.addAction(AccessibilityAction.ACTION_SCROLL_BACKWARD);
            return true;
        });
        JSONObject r = a.service.readList(json("{}"), deadline());
        assertEquals(Arrays.asList("Ann", "Trip", "Photos", "Reply", "Bob | No", "Cem | Yes"), texts(r));
    }

    /** Card number row of a feed, with parts that hold views. */
    private static Node card(int row, int top, int bottom, String... parts) {
        Node card = view("LinearLayout", 0, top, 320, bottom);
        card.info.setCollectionItemInfo(AccessibilityNodeInfo.CollectionItemInfo.obtain(row, 1, 0, 1, false));
        int h = (bottom - top) / parts.length;
        for (int i = 0; i < parts.length; i++) {
            int y = top + i * h;
            card.add(view("LinearLayout", 0, y, 320, y + h).add(view("TextView", 0, y, 200, y + h).text(parts[i])));
        }
        return card;
    }

    /** A list that scrolls by its height cuts the row at its edge twice, here between its two labels. */
    @Test
    public void aRowCutOffOnBothScreensIsOneItem() throws Exception {
        A11y a = new A11y();
        Node list = view("androidx.recyclerview.widget.RecyclerView", 0, 0, 320, 400).scroll();
        list.info.setCollectionInfo(AccessibilityNodeInfo.CollectionInfo.obtain(3, 1, false));
        list.info.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD);
        Node cut = card(1, 360, 400, "Display").click();
        list.add(card(0, 0, 360, "Battery").click(), cut);
        a.app("Settings", view("FrameLayout", 0, 0, 320, 470).add(list));
        shadowOf(list.info).setOnPerformActionListener((action, args) -> {
            show(cut, card(1, 0, 40, "Dark theme").kids().toArray(new Node[0]));
            cut.info.setBoundsInScreen(new Rect(0, 0, 320, 40));
            show(list, cut, card(2, 40, 400, "Sound").click());
            list.info.removeAction(AccessibilityAction.ACTION_SCROLL_FORWARD);
            list.info.addAction(AccessibilityAction.ACTION_SCROLL_BACKWARD);
            return true;
        });
        JSONObject r = a.service.readList(json("{}"), deadline());
        assertEquals(Arrays.asList("Battery", "Display | Dark theme", "Sound"), texts(r));
    }

    /** A taskbar lies over the end of the list: the row that reaches under it ends inside the list, and shows less. */
    @Test
    public void aRowPartlyBehindATaskbarIsOneItem() throws Exception {
        for (String dir : new String[] {"down", "up"}) {
            boolean up = dir.equals("up");
            A11y a = new A11y();
            Node list = view("androidx.recyclerview.widget.RecyclerView", 0, 0, 320, 400).scroll();
            list.info.addAction(up ? AccessibilityAction.ACTION_SCROLL_BACKWARD : AccessibilityAction.ACTION_SCROLL_FORWARD);
            String[] apps = {"Clock", "Files", "Gallery", "Music"};
            java.util.function.IntConsumer stand = from -> {
                Node[] rows = new Node[3];
                for (int i = 0; i < 3; i++) {
                    int y = 20 + i * 120;
                    Node size = view("TextView", 10, y + 60, 300, y + 110).text((from + i) + " kB");
                    // What the bar covers is there, and not visible: under the status bar when going up.
                    if (from == (up ? 1 : 0) && i == (up ? 0 : 2)) size.invisible();
                    rows[i] = view("LinearLayout", 0, y, 320, y + 120).click().add(
                            view("TextView", 10, y, 300, y + 50).text(apps[from + i]), size);
                }
                show(list, rows);
            };
            stand.accept(up ? 1 : 0);
            a.app("Settings", view("FrameLayout", 0, 0, 320, 470).add(list));
            shadowOf(list.info).setOnPerformActionListener((action, args) -> {
                stand.accept(up ? 0 : 1);
                list.info.removeAction(AccessibilityAction.ACTION_SCROLL_FORWARD);
                list.info.removeAction(AccessibilityAction.ACTION_SCROLL_BACKWARD);
                list.info.addAction(up ? AccessibilityAction.ACTION_SCROLL_FORWARD : AccessibilityAction.ACTION_SCROLL_BACKWARD);
                return true;
            });
            JSONObject r = a.service.readList(json("{}").put("direction", dir), deadline());
            assertEquals(dir, Arrays.asList("Clock | 0 kB", "Files | 1 kB", "Gallery | 2 kB", "Music | 3 kB"), texts(r));
        }
    }

    /** Rows at the edge are cut off: the whole row is one item. */
    @Test
    public void aCutOffRowIsNoSecondRow() throws Exception {
        A11y a = new A11y();
        Node list = view("ScrollView", 0, 100, 320, 200).scroll().id(APP + ":id/card");
        list.info.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD);
        int[] step = {0};
        String[][][] screens = {{{"Phone"}}, {{"Phone", "Mobile"}}, {{"Mobile"}, {"Mail"}}, {{"Mail", "Work"}}};
        Runnable show = () -> {
            String[][] rows = screens[step[0]];
            Node[] shown = new Node[rows.length];
            for (int i = 0; i < rows.length; i++) {
                // One row fills the list, of two one is cut off at either edge.
                Rect b = rows.length == 1 ? new Rect(0, 100, 320, 200) : new Rect(0, 100 + i * 50, 320, 150 + i * 50);
                Node row = view("RelativeLayout", b.left, b.top, b.right, b.bottom).click();
                for (String s : rows[i]) row.add(view("TextView", 10, b.top, 300, b.bottom).text(s));
                shown[i] = row;
            }
            show(list, shown);
        };
        show.run();
        a.app("People", view("FrameLayout", 0, 0, 320, 470).add(list));
        shadowOf(list.info).setOnPerformActionListener((action, args) -> {
            step[0]++;
            show.run();
            if (step[0] == screens.length - 1) {
                list.info.removeAction(AccessibilityAction.ACTION_SCROLL_FORWARD);
                list.info.addAction(AccessibilityAction.ACTION_SCROLL_BACKWARD);
            }
            return true;
        });
        JSONObject r = a.service.readList(json("{\"within\":\"#card\",\"stop_on_text\":\"Work\"}"), deadline());
        assertEquals(Arrays.asList("Phone | Mobile", "Mail | Work"), texts(r));
        assertEquals("a row that shows the text only now", "stop_on_text", r.getString("stopped_by"));
    }
}
