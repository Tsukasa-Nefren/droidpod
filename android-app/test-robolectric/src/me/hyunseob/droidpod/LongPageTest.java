package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.graphics.Rect;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction;
import android.view.accessibility.AccessibilityWindowInfo;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.TreeSet;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.RealObject;
import org.robolectric.shadows.ShadowAccessibilityNodeInfo;
import org.robolectric.shadows.ShadowAccessibilityService;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.util.ReflectionHelpers;

/**
 * Lists that go further in one scroll than they show: a web page with bars
 * that loads more rows whenever its end comes near, and lists of apps that
 * jump. No row may be passed without a word.
 */
@RunWith(RobolectricTestRunner.class)
@Config(qualifiers = "xxhdpi", shadows = LongPageTest.Live.class)
public class LongPageTest {
    private static final String APP = "com.example.planner", ID = "test.id";
    private static final int VIEW = 1200, BAR = 150, ROW = 130;
    private Thread ticker;
    private volatile boolean ticking;

    /** What happens later, and when. */
    private static final PriorityQueue<Object[]> later = new PriorityQueue<>((a, b) -> Long.compare((Long) a[0], (Long) b[0]));

    /** A sleep moves the clock at once, so whoever looks at a node hears first what is due. */
    private static void hear() {
        synchronized (later) {
            while (!later.isEmpty() && (Long) later.peek()[0] <= SystemClock.uptimeMillis()) ((Runnable) later.poll()[1]).run();
        }
    }

    private static void in(int ms, Runnable what) {
        synchronized (later) {
            later.add(new Object[] {SystemClock.uptimeMillis() + ms, what});
        }
    }

    @Before
    public void freshInstall() {
        TestApp.reset();
        A11y.reset();
        Live.all.clear();
        Live.asked.clear();
        Live.others = false;
        Live.slow = 0;
        synchronized (later) {
            later.clear();
        }
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5));
        ticking = true;
        ticker = new Thread(() -> {
            while (ticking) {
                ShadowSystemClock.advanceBy(Duration.ofMillis(4));
                hear();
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

    /** Robolectric hands out copies of nodes; here a copy is the same node, and is read anew. */
    @Implements(AccessibilityNodeInfo.class)
    public static final class Live extends ShadowAccessibilityNodeInfo {
        static final Map<Integer, Node> all = new HashMap<>();
        /** The nodes that were asked for what is in them. */
        static final java.util.Set<Integer> asked = java.util.concurrent.ConcurrentHashMap.newKeySet();
        /** The browser tells of another node when it is asked for one again. */
        static volatile boolean others;
        /** So many milliseconds the browser takes to tell of one node. */
        static volatile int slow;
        @RealObject private AccessibilityNodeInfo copy;

        @Implementation
        @Override
        protected AccessibilityNodeInfo getChild(int index) {
            asked.add(copy.getExtras().getInt(ID));
            if (slow > 0) {
                ShadowSystemClock.advanceBy(Duration.ofMillis(slow));
                hear();
            }
            return super.getChild(index);
        }

        @Implementation
        protected boolean refresh() {
            hear();
            Node n = all.get(copy.getExtras().getInt(ID));
            if (others && n != null && n.info != copy) copy.getExtras().putInt(ID, copy.getExtras().getInt(ID) + 5000);
            if (n == null || others) return true;
            if (n.info == copy) return true;
            synchronized (later) {
                Rect b = new Rect();
                n.info.getBoundsInScreen(b);
                copy.setBoundsInScreen(b);
                copy.setVisibleToUser(n.info.isVisibleToUser());
                copy.setText(n.info.getText());
                copy.setContentDescription(n.info.getContentDescription());
                copy.setCollectionItemInfo(n.info.getCollectionItemInfo());
                copy.getExtras().putAll(n.info.getExtras());
                List<AccessibilityNodeInfo> kids = ReflectionHelpers.getField(shadowOf(n.info), "children");
                ReflectionHelpers.setField(this, "children", kids == null ? null : new ArrayList<>(kids));
                for (AccessibilityAction a : new ArrayList<>(copy.getActionList())) copy.removeAction(a);
                for (AccessibilityAction a : n.info.getActionList()) copy.addAction(a);
            }
            return true;
        }

        @Implementation
        @Override
        public boolean equals(Object o) {
            int id = copy.getExtras().getInt(ID);
            return o == copy || id > 0 && o instanceof AccessibilityNodeInfo && ((AccessibilityNodeInfo) o).getExtras().getInt(ID) == id;
        }

        @Implementation
        @Override
        public int hashCode() {
            return copy.getExtras().getInt(ID);
        }
    }

    private static Node node(String cls, String role) {
        Node n = Node.of(APP, cls.contains(".") ? cls : "android.widget." + cls, 0, 0, 1000, VIEW);
        if (role != null) n.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", role);
        n.info.getExtras().putInt(ID, Live.all.size() + 1);
        Live.all.put(Live.all.size() + 1, n);
        return n;
    }

    private static long deadline() {
        return SystemClock.uptimeMillis() + 110_000;
    }

    private static List<String> texts(JSONObject r) throws Exception {
        List<String> out = new ArrayList<>();
        JSONArray items = r.getJSONArray("items");
        for (int i = 0; i < items.length(); i++) out.add(items.getJSONObject(i).getString("text"));
        return out;
    }

    /**
     * A page as Chromium scrolls it. It goes no further than where it ended when the browser last read all of it, which
     * it does after a scroll, not when rows come in; standing there it does not offer to go down. Asked to show what is
     * out of view it brings that to the middle, wherever that is.
     */
    private static final class Page {
        final A11y a = new A11y();
        final Node root = node("FrameLayout", null), page = node("android.webkit.WebView", "rootWebArea").scroll();
        final Node list = node("android.view.View", "genericContainer");
        final Node more = node("TextView", "staticText").text("Loading more");
        final Node layer = node("android.view.View", "genericContainer");
        final List<Node> rows = new ArrayList<>();
        final List<String> did = new ArrayList<>();
        final int height, all;
        final java.util.function.IntConsumer fill;
        /** So many rows come at a time, all of them at first when this is 0. */
        final int batch;
        int offset;
        private int known, end;
        /** The first scroll from here on goes this much further than it was asked to. */
        int jumpsAt = -1, jump;
        boolean staysThere, astray;
        /** Since it is a list in the page the browser does not read its end anew, and what it is asked to do comes so late. */
        int late = -1;
        /** The row that is closed: it takes no room, and once the page was scrolled to it Chrome has its field across that line. */
        int closed = -1;
        /** What is in that row is only cut off, and says the place it would have. */
        boolean keepsHeight;
        /** So much room is left below that row. */
        int gap;
        /** The list has the height of the view, and its rows go on below it. */
        boolean setHeight;
        /** Each part of a row starts on the line that the one before it ends on, as the pieces of a paragraph do. */
        boolean flows;
        /** The last part of a row goes a little into the next row. */
        boolean rounds;
        /** The head of a section that starts there: once it has come to the top of the view it stays, under the bar. */
        Node head;
        int headAt, headStays;
        /** What floats at the edge of the page, so far below its start, wherever it is in the tree. */
        Node floats;
        int floatsAt, floatsTo = 300;
        /** Rows come so long after the end came near, and the page then goes on by so much without being asked. */
        int loadsIn = 300, goesOn;

        Page(int all, int batch, int height, java.util.function.BiConsumer<Node, Integer> filler) {
            this.all = all;
            this.batch = batch;
            this.height = height;
            fill = i -> {
                Node row = node("android.view.View", "listItem");
                filler.accept(row, i);
                rows.add(row);
                list.add(row);
            };
            for (int i = 0; i < (batch == 0 ? all : batch); i++) fill.accept(i);
            page.info.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD);
            page.info.addAction(AccessibilityAction.ACTION_SCROLL_BACKWARD);
            for (int id : new int[] {android.R.id.accessibilityActionScrollUp, android.R.id.accessibilityActionPageUp}) {
                page.info.addAction(new AccessibilityAction(id, null));
            }
            float density = RuntimeEnvironment.getApplication().getResources().getDisplayMetrics().density;
            shadowOf(page.info).setOnPerformActionListener((action, args) -> {
                synchronized (later) {
                    boolean whole = action == android.R.id.accessibilityActionPageDown || action == android.R.id.accessibilityActionPageUp;
                    boolean up = action == android.R.id.accessibilityActionPageUp || action == android.R.id.accessibilityActionScrollUp;
                    int by = Math.round(VIEW * (whole ? 1 : .8f) / density);
                    did.add((whole ? "page " : "scroll ") + (up ? "up" : "down"));
                    if (!up && known >= end || up && staysThere) return false;
                    if (late >= 0) {
                        in(late, () -> move(Math.max(0, Math.min(end, known + (up ? -1 : 1) * Math.round(VIEW * .8f)))));
                        return true;
                    }
                    int to = Math.max(0, Math.min(end, known + (up ? -by : by)));
                    if (!up && jumpsAt >= 0 && to > jumpsAt) {
                        to = Math.min(end, to + jump);
                        jumpsAt = -1;
                    }
                    move(to);
                    return true;
                }
            });
            Node bar = fixed("Planner", 0, BAR, 0, 1000), buy = fixed("Buy", VIEW - BAR, VIEW, 0, 1000),
                    round = fixed("Top", 900, 1000, 840, 980);
            root.add(node("android.webkit.WebView", null).add(page.add(bar, list, more, buy, round, layer)));
            for (Node n : Live.all.values()) shown(n);
            AccessibilityWindowInfo w = a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Planner", new Rect(0, 0, 1000, VIEW), root);
            shadowOf(w).setActive(true);
            shadowOf(w).setFocused(true);
            shadowOf(a.service).setRootInActiveWindow(root.info);
            stand(0);
            tell();
        }

        private Node fixed(String text, int top, int bottom, int left, int right) {
            Node n = node("TextView", "staticText").text(text);
            put(n, top, bottom, left, right);
            return n;
        }

        private int length() {
            return BAR + rows.size() * height + ROW + BAR;
        }

        private void put(Node n, int top, int bottom, int left, int right) {
            Rect b = new Rect(left, Math.max(0, Math.min(VIEW, top)), right, Math.max(0, Math.min(VIEW, bottom)));
            n.info.setBoundsInScreen(b);
            n.info.setVisibleToUser(b.height() > 0);
            n.info.getExtras().putInt(WebScroll.TOP, top);
            n.info.getExtras().putInt(WebScroll.BOTTOM, bottom);
            n.info.getExtras().putInt(WebScroll.LEFT, left);
            n.info.getExtras().putInt(WebScroll.RIGHT, right);
            n.info.getExtras().putBoolean("AccessibilityNodeInfo.offscreen", b.height() == 0);
        }

        private void stand(int y) {
            offset = y;
            int top = BAR - y, end = top + rows.size() * height;
            put(list, top, setHeight ? top + VIEW : end, 0, 1000);
            put(more, end, end + ROW, 0, 1000);
            put(layer, end + ROW + BAR, end + ROW + BAR, 0, 1000);
            if (head != null) put(head, Math.max(headStays, headAt - y), Math.max(headStays, headAt - y) + 100, 0, 1000);
            for (int i = 0; i < rows.size(); i++, top += height) {
                List<Node> in = rows.get(i).kids();
                if (i == closed) {
                    for (Node k : in) put(k, top, top, 40, 960);
                    if (did.contains("show")) put(in.get(1), top - height / 4, top + height / 4, 40, 960);
                    else if (keepsHeight) in.get(1).info.getExtras().putInt(WebScroll.BOTTOM, top + height / 2);
                    top -= height - gap;
                    continue;
                }
                put(rows.get(i), top, top + height, 0, 1000);
                for (int k = 0; k < in.size(); k++) {
                    if (flows) put(in.get(k), top + height * k / (in.size() + 1), top + height * (k + 2) / (in.size() + 1), 40, 960);
                    else put(in.get(k), top + height * k / in.size(), top + height * (k + 1) / in.size() + (rounds && k == in.size() - 1 ? height / 14 : 0), 40, 960);
                    Bundle at = new Bundle(in.get(k).info.getExtras());
                    for (Node n : in.get(k).kids()) put(n, at.top, at.bottom, 40, 960);
                }
            }
            if (floats != null) put(floats, floatsAt - y, floatsAt - y + 100, 0, floatsTo);
        }

        private void move(int to) {
            int by = to - offset;
            stand(to);
            // For a moment what stays in its place seems to have gone along.
            for (Node n : page.kids()) if (n != list && n != more && n != layer && n != head) slip(n, -by);
            in(90, () -> {
                for (Node n : page.kids()) if (n != list && n != more && n != layer && n != head) slip(n, by);
            });
            in(150, this::tell);
            if (rows.size() < all && to + VIEW + ROW > length()) {
                in(loadsIn, () -> {
                    for (int i = 0; i < batch && rows.size() < all; i++) fill.accept(rows.size());
                    for (Node n : Live.all.values()) shown(n);
                    list.into(page.info.getWindow());
                    stand(offset);
                    if (goesOn > 0) move(Math.min(length() - VIEW, offset + goesOn));
                });
            }
        }

        private void slip(Node n, int by) {
            Rect b = new Rect();
            n.info.getBoundsInScreen(b);
            put(n, n.info.getExtras().getInt(WebScroll.TOP) + by, n.info.getExtras().getInt(WebScroll.BOTTOM) + by, b.left, b.right);
        }

        private void tell() {
            known = offset;
            if (late < 0 || end == 0) end = length() - VIEW;
            for (int id : new int[] {android.R.id.accessibilityActionScrollDown, android.R.id.accessibilityActionPageDown}) {
                AccessibilityAction down = new AccessibilityAction(id, null);
                page.info.removeAction(down);
                if (known < end) page.info.addAction(down);
            }
            page.info.removeAction(AccessibilityAction.ACTION_SCROLL_FORWARD);
            if (known < end) page.info.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD);
            AccessibilityEvent e = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_SCROLLED);
            e.setScrollY(offset);
            e.setMaxScrollY(end);
            ReflectionHelpers.setField(android.view.accessibility.AccessibilityRecord.class, e, "mSourceWindowId", page.info.getWindowId());
            a.service.onAccessibilityEvent(e);
        }

        private void shown(Node n) {
            if (n != page) shadowOf(n.info).setOnPerformActionListener((action, args) -> {
                if (action != android.R.id.accessibilityActionShowOnScreen) {
                    did.add((action == AccessibilityNodeInfo.ACTION_SET_TEXT ? "type " : "act on ") + n.info.getViewIdResourceName());
                    if (action == AccessibilityNodeInfo.ACTION_SET_TEXT) {
                        n.text(args.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE).toString());
                    }
                    return true;
                }
                synchronized (later) {
                    int top = n.info.getExtras().getInt(WebScroll.TOP) + offset, bottom = n.info.getExtras().getInt(WebScroll.BOTTOM) + offset;
                    did.add("show");
                    if (staysThere) return false;
                    int to = bottom <= offset || top >= offset + VIEW ? (top + bottom - VIEW) / 2 : top < offset ? top : bottom - VIEW;
                    if (astray) to = length();
                    astray = false;
                    move(Math.max(0, Math.min(length() - VIEW, to)));
                }
                return true;
            });
        }

        /** The rows whose first line is in view between the bars. */
        List<Integer> seen() {
            List<Integer> out = new ArrayList<>();
            for (int i = 0; i < rows.size(); i++) {
                Bundle at = new Bundle(rows.get(i).kids().get(0).info.getExtras());
                if (at.top >= BAR && at.bottom <= VIEW - BAR) out.add(i);
            }
            return out;
        }

        JSONObject read(String args) throws Exception {
            did.clear();
            return a.service.readList(new JSONObject(args), deadline());
        }

        JSONObject type(String args) throws Exception {
            did.clear();
            return a.service.typeText(new JSONObject(args), deadline());
        }

        JSONObject scroll(String args) throws Exception {
            did.clear();
            return a.service.scroll(new JSONObject(args), deadline());
        }
    }

    /** Where a node is on the screen, also out of view. */
    private static final class Bundle {
        final int top, bottom;

        Bundle(android.os.Bundle extras) {
            top = extras.getInt(WebScroll.TOP);
            bottom = extras.getInt(WebScroll.BOTTOM);
        }
    }

    private static Page planner() {
        return planner(84);
    }

    private static Page planner(int all) {
        return new Page(all, 14, ROW, (row, i) -> row.add(node("TextView", "staticText").text("Course " + i),
                node("TextView", "staticText").text(i * 3 + " euros")));
    }

    private static List<String> courses() {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < 84; i++) out.add("Course " + i + " | " + i * 3 + " euros");
        return out;
    }

    /** The page has got more rows by the time it stands at its end: it was sent to its new end, and 34 of 84 rows were missing. */
    @Test
    public void aPageThatGrowsWhileItIsReadIsReadInFull() throws Exception {
        for (String more : new String[] {"", ",\"settle\":\"fast\""}) {
            Page p = planner();
            JSONObject r = p.read("{\"max_scrolls\":30,\"max_items\":200" + more + "}");
            List<String> read = texts(r);
            read.removeIf(t -> !t.startsWith("Course"));
            assertEquals(p.did.toString() + r, courses(), read);
            assertTrue(r.toString(), r.getBoolean("reached_end"));
            assertFalse(r.toString(), r.getBoolean("truncated") || r.has("rows_skipped"));
            assertTrue("so many scrolls: " + r.getInt("scrolls"), r.getInt("scrolls") <= 24);
        }
    }

    /** While a page gives way to the next one the browser can tell of another node in place of one that was there. */
    @Test
    public void aPageThatIsReplacedMeanwhileIsNoError() throws Exception {
        for (String args : new String[] {"{\"max_scrolls\":3}", "{\"max_scrolls\":3,\"direction\":\"up\"}"}) {
            Live.others = false;
            Page p = new Page(84, 0, ROW, (row, i) -> row.add(node("TextView", "staticText").text("Course " + i)));
            p.stand(20 * ROW);
            p.tell();
            Runnable[] wait = new Runnable[1];
            wait[0] = () -> {
                Live.others = !p.did.isEmpty();
                if (p.did.isEmpty()) in(5, wait[0]);
            };
            in(5, wait[0]);
            try {
                JSONObject r = p.read(args);
                assertFalse(r.toString(), r.has("rows_skipped"));
            } catch (BridgeException e) {
                assertFalse(e.toString(), "internal_error".equals(e.code));
            }
            assertTrue(args, Live.others);
        }
    }

    /** The browser tells of the whole page at once: a text far away needs no search by scrolling. */
    @Test
    public void aTextFarAwayOnThePageTakesOneStep() throws Exception {
        for (String what : new String[] {"down", "up", "part of it", "astray", "near", "refused", "closed", "closed before a gap", "over an edge", "one scroll"}) {
            Page p = new Page(84, 0, ROW, (row, i) -> row.add(node("TextView", "staticText").text((i % 20 == 19 ? "Discount " : "Course ") + i),
                    node("TextView", "staticText").text(i * 3 + " euros")));
            boolean up = what.equals("up");
            if (up) p.stand(p.length() - VIEW);
            if (up) p.tell();
            p.astray = what.equals("astray");
            p.staysThere = what.equals("refused");
            boolean closed = what.startsWith("closed");
            p.rounds = what.equals("over an edge");
            if (what.endsWith("gap")) p.gap = ROW / 2;
            if (closed) p.closed = 60;
            if (closed || p.rounds) p.stand(0);
            String text = closed ? "180 euros" : up ? "Course 7" : what.equals("part of it") ? "Discount" : what.equals("near") ? "Course 12" : "Course 60";
            JSONObject r = p.scroll("{\"until_text\":\"" + text + "\",\"exact\":" + !what.equals("part of it") + ",\"direction\":\"" + (up ? "up" : "down")
                    + "\",\"max_scrolls\":" + (what.equals("one scroll") ? 1 : 25) + "}");
            boolean jumps = up || p.rounds || what.equals("down") || what.equals("part of it") || what.equals("astray");
            String did = p.did.toString();
            assertEquals(what + did + r, !closed && !what.equals("one scroll"), r.getBoolean("found"));
            assertEquals(what, jumps ? what.equals("astray") ? "[show, show]" : "[show]" : what.equals("refused") ? "[show, page down]" : "[page down]",
                    jumps ? did : did.replaceAll("(page|scroll) down(, (page|scroll) down)*", "page down"));
            if (jumps) assertEquals(what + r, 1, r.getInt("scrolls"));
            if (jumps && !what.equals("part of it")) assertTrue(what + p.seen(), p.seen().contains(up ? 7 : 60));
            // The first one below, not one farther down.
            if (what.equals("part of it")) assertTrue(what + p.seen(), p.seen().contains(19) && !p.seen().contains(39));
        }
    }

    /** Which one is the next, where it starts, and what is not there for anybody to see. */
    @Test
    public void theRightTextFarAwayIsGoneTo() throws Exception {
        // A section has the name of its heading, and is higher than the view: its middle is not what was asked for.
        for (String dir : new String[] {"down", "up"}) {
            Page p = new Page(20, 0, 1400, (row, i) -> row.desc("Chapter " + i).add(node("TextView", "staticText").text("Chapter " + i),
                    node("TextView", "staticText").text("One"), node("TextView", "staticText").text("Two"), node("TextView", "staticText").text("Three")));
            int row = dir.equals("up") ? 4 : 12;
            if (dir.equals("up")) p.stand(p.length() - VIEW);
            p.tell();
            JSONObject r = p.scroll("{\"until_text\":\"Chapter " + row + "\",\"exact\":true,\"direction\":\"" + dir + "\"}");
            assertTrue(dir + r, r.getBoolean("found"));
            assertEquals(dir, "[show]", p.did.toString());
            assertTrue(dir + p.seen(), p.seen().contains(row));
        }
        // In the column beside it stands the same word higher up, though it comes later in the tree.
        Page p = new Page(84, 0, ROW, (row, i) -> row.add(node("TextView", "staticText").text("Course " + i)));
        p.head = node("TextView", "staticText").text("Course 60");
        p.headAt = 3000;
        p.headStays = -100_000;
        p.page.add(p.head).into(p.page.info.getWindow());
        p.shown(p.head);
        p.stand(0);
        p.tell();
        JSONObject r = p.scroll("{\"until_text\":\"Course 60\",\"exact\":true}");
        assertTrue(r.toString(), r.getBoolean("found"));
        assertEquals("[show]", p.did.toString());
        assertTrue("at " + p.offset, p.offset > 1800 && p.offset < 3000);
        // A piece of a text shares its lines with the link before it and with what goes on after it.
        for (int part = 0; part < 3; part++) {
            p = new Page(40, 0, 240, (row, i) -> row.add(node("TextView", "staticText").text("Begin " + i),
                    node("android.view.View", "link").click().text("Link " + i), node("TextView", "staticText").text("End " + i)));
            p.flows = true;
            p.stand(0);
            p.tell();
            r = p.scroll("{\"until_text\":\"" + new String[] {"Begin", "Link", "End"}[part] + " 30\",\"exact\":true}");
            assertTrue(part + "" + p.did + r, r.getBoolean("found"));
            assertEquals(part + "", "[show]", p.did.toString());
        }
        // An answer that is folded away is passed by, and the one in the open found.
        p = new Page(84, 0, ROW, (row, i) -> row.add(node("TextView", "staticText").text("Course " + i),
                node("TextView", "staticText").text((i == 72 ? 180 : i * 3) + " euros")));
        p.closed = 60;
        p.keepsHeight = true;
        p.stand(0);
        r = p.scroll("{\"until_text\":\"180 euros\",\"exact\":true,\"max_scrolls\":25}");
        assertTrue(p.did + "" + r, r.getBoolean("found"));
        assertTrue(p.did + " " + p.seen() + r.getJSONObject("match"), p.seen().contains(72));
        assertEquals(p.did + "" + r, "show", p.did.get(0));
        assertTrue("" + p.did, p.did.size() > 1);
    }

    /** To read a long article in full takes seconds: what lies behind the view is not asked for what is ahead of it, unless only that is left. */
    @Test
    public void whatLiesBehindTheViewIsLeftForLast() throws Exception {
        for (String what : new String[] {"down", "up", "set height"}) {
            Page p = new Page(84, 0, ROW, (row, i) -> row.add(node("android.view.View", "genericContainer").add(node("TextView", "staticText").text("Course " + i))));
            boolean up = what.equals("up");
            p.setHeight = what.equals("set height");
            p.stand(40 * ROW);
            p.tell();
            Live.asked.clear();
            JSONObject r = p.scroll("{\"until_text\":\"Course " + (up ? 5 : 75) + "\",\"exact\":true,\"direction\":\"" + (up ? "up" : "down") + "\"}");
            assertTrue(what + r, r.getBoolean("found"));
            assertEquals(what, "[show]", p.did.toString());
            int behind = 0;
            for (int i = up ? 60 : 0; i < (up ? 84 : 30); i++) if (Live.asked.contains(p.rows.get(i).kids().get(0).info.getExtras().getInt(ID))) behind++;
            assertEquals(what, 0, behind);
        }
    }

    /** A box that floats in a section goes on below its end, and there it comes before the sections after it. */
    @Test
    public void whatFloatsOutOfASectionThatHasEndedIsNotPassed() throws Exception {
        int high = 600;
        for (int at : new int[] {17, 28}) {
            Page p = new Page(30, 0, high, (row, i) -> {
                row.add(node("TextView", "staticText").text("Course " + i));
                if (i == 10) row.add(node("TextView", "staticText").text("Course 24"));
            });
            p.floats = p.rows.get(10).kids().get(1);
            p.floatsAt = BAR + at * high;
            p.stand(13 * high);
            p.tell();
            JSONObject r = p.scroll("{\"until_text\":\"Course 24\",\"exact\":true,\"direction\":\"down\"}");
            assertTrue(at + "" + r, r.getBoolean("found"));
            assertEquals(at + "" + r, "[show]", p.did.toString());
            assertTrue(at + " stands at " + p.offset, p.offset < BAR + Math.min(at, 24) * high && p.offset + VIEW > BAR + Math.min(at, 24) * high);
        }
    }

    /** The box with the facts beside an article is in its first section, before most of the text, and longer than all of that. */
    @Test
    public void whatFloatsBesideALongTextIsSeen() throws Exception {
        for (int high : new int[] {600, 200}) {
            Page p = new Page(40, 0, high, (row, i) -> {
                row.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "genericContainer");
                row.add(node("TextView", "staticText").text("Course " + i));
                for (int k = 0; i == 10 && k < 8; k++) row.add(node("TextView", "staticText").text(k == 0 ? "Climate" : "Line " + k));
            });
            p.floats = p.rows.get(10).kids().get(1);
            p.floatsAt = BAR + 14 * high;
            p.stand(13 * high);
            p.tell();
            String tree = p.a.service.getTree(new JSONObject()).toString();
            assertTrue(tree, tree.contains("Climate") && tree.contains("Course 13") && !tree.contains("Line 1") && !tree.contains("Course 10"));
            assertEquals(1, p.a.service.find(new JSONObject("{\"text\":\"Climate\"}")).getInt("count"));
            p.stand(0);
            p.tell();
            JSONObject r = p.scroll("{\"until_text\":\"Climate\",\"exact\":true,\"direction\":\"down\"}");
            assertTrue(r.toString(), r.getBoolean("found"));
            assertEquals(high + " stands at " + p.offset, "[show]", p.did.toString());
        }
    }

    /** A box of a page that is out of view, so far below the start of it. */
    private static Node away(Page p, int top, Node... in) {
        Node box = node("android.view.View", "genericContainer").add(in);
        p.put(box, top - p.offset, top - p.offset + BAR, 0, 1000);
        return box;
    }

    private static Node fixed(Page p, int top, int bottom, Node... in) {
        Node bar = node("android.view.View", "navigation").add(in);
        p.put(bar, top, bottom, 0, 1000);
        for (int i = 0; i < in.length; i++) p.put(in[i], top + 10, bottom - 10, 1000 * i / in.length, 1000 * (i + 1) / in.length);
        return bar;
    }

    /**
     * A page keeps its header at the top of the view, and the box that holds its place in the text scrolls away. What it
     * lays over its lower edge can be in a box at its very end.
     */
    @Test
    public void aHeaderInABoxOutOfViewIsSeen() throws Exception {
        seesFixed(true);
    }

    @Test
    public void aNoticeInABoxOutOfViewIsSeen() throws Exception {
        seesFixed(false);
    }

    private static void seesFixed(boolean header) throws Exception {
        Page p = form();
        touches(p);
        p.stand(1500);
        Node market = node("Button", "button").click().text("Market"), mine = node("Button", "button").click().text("Mine");
        Node box = header ? away(p, 0, away(p, 0, fixed(p, 0, 2 * BAR, market, mine)))
                : away(p, 4500, away(p, 4500, away(p, 4500), fixed(p, VIEW - 2 * BAR, VIEW, market, mine)));
        p.page.add(box);
        // What is in view can have many more such boxes, with nothing on the screen in them.
        for (Node row : p.rows.subList(12, 20)) for (int i = 0; i < 6; i++) row.add(away(p, 4500, away(p, 4500), away(p, 4500), away(p, 4500), away(p, 4500)));
        if (header) java.util.Collections.rotate(ReflectionHelpers.<List<?>>getField(shadowOf(p.page.info), "children"), 1);
        for (Node n : Live.all.values()) p.shown(n);
        p.page.into(p.page.info.getWindow());
        p.tell();
        assertFalse(box.info.isVisibleToUser());
        String tree = p.a.service.getTree(new JSONObject()).toString();
        assertTrue(tree, tree.contains("Market") && tree.contains("Mine"));
        assertEquals(1, p.a.service.find(new JSONObject("{\"text\":\"Market\"}")).getInt("count"));
        // Half under the header a field is touched below that, and one that is all under the notice gets the click itself.
        int at = header ? 12 : 18;
        Bundle field = new Bundle(p.rows.get(at).kids().get(1).info.getExtras());
        assertTrue(header ? field.top < 2 * BAR && field.bottom > 2 * BAR : field.top > VIEW - 2 * BAR);
        p.did.clear();
        JSONObject r = p.a.service.click(new JSONObject("{\"node_id\":" + idIn(p, "#f" + at) + ",\"return_tree\":false}"));
        assertEquals(r.toString(), "sent", r.getString("outcome"));
        assertEquals(r.toString(), header ? "[tap]" : "[act on f18]", p.did.toString());
        if (header) assertTrue(r.toString(), r.getInt("y") > 2 * BAR);
    }

    /** A long page takes seconds to read, and by the end of that it can show what was not there at the start. */
    @Test
    public void whatComesWhileALongPageIsReadIsFound() throws Exception {
        Page p = form();
        Live.slow = 25;
        Live.asked.clear();
        Runnable[] wait = new Runnable[1];
        wait[0] = () -> {
            // Out of view: only the search of all the page asks for it.
            if (!Live.asked.contains(p.rows.get(25).info.getExtras().getInt(ID))) {
                in(5, wait[0]);
                return;
            }
            Node comment = node("EditText", "textField").edit().click().id("comment");
            p.shown(comment);
            p.layer.add(comment).into(p.page.info.getWindow());
            p.put(p.layer, 300, 400, 0, 1000);
            p.put(comment, 300, 400, 0, 1000);
        };
        in(5, wait[0]);
        JSONObject r = p.type("{\"target\":{\"res_id\":\"comment\"},\"text\":\"Ada\",\"return_tree\":false}");
        assertEquals(r.toString(), "sent", r.optString("outcome"));
        assertFalse(r.toString(), p.did.contains("show"));
    }

    /** When a box that much runs out of cannot be read to its end in time, the nearer of two matches is not passed for that. */
    @Test
    public void aSlowPageDoesNotHideTheNearerMatch() throws Exception {
        Page p = new Page(84, 0, ROW, (row, i) -> row.add(node("TextView", "staticText").text(i == 52 || i == 80 ? "Reply" : "Course " + i)));
        p.setHeight = true;
        p.stand(40 * ROW);
        p.tell();
        Live.slow = 15;
        JSONObject r = p.scroll("{\"until_text\":\"Reply\",\"exact\":true,\"direction\":\"down\"}");
        assertTrue(r.toString(), r.getBoolean("found"));
        assertTrue(p.did + " stands at " + p.offset, p.rows.get(52).info.isVisibleToUser());
    }

    /** Nothing that starts below the view ends above it, so a search up need not look there when it finds nothing. */
    @Test
    public void aSearchUpInVainLeavesWhatIsBelow() throws Exception {
        Page p = new Page(84, 0, ROW, (row, i) -> row.add(node("TextView", "staticText").text("Course " + i)));
        p.stand(6 * ROW);
        p.tell();
        Live.asked.clear();
        JSONObject r = p.scroll("{\"until_text\":\"Nowhere\",\"exact\":true,\"direction\":\"up\",\"max_scrolls\":2}");
        assertFalse(r.toString(), r.getBoolean("found"));
        assertFalse(r.toString(), Live.asked.contains(p.rows.get(70).info.getExtras().getInt(ID)));
    }

    /** Another page in a frame is a part of this one: its fields are found once, and its edges cut nothing off. */
    @Test
    public void aFrameInAPageIsAPartOfIt() throws Exception {
        for (String target : new String[] {"inner", "f24"}) {
            Page p = new Page(30, 0, ROW, (row, i) -> {
                // Of this one the view shows only the upper edge at first.
                if (i == 8) row.add(node("android.webkit.WebView", "rootWebArea").add(node("EditText", "textField").edit().click().id("inner")));
                row.add(node("TextView", "staticText").text("Field " + i), node("EditText", "textField").edit().click().id("f" + i));
                if (i == 1) row.add(node("android.webkit.WebView", "rootWebArea"));
            });
            boolean inner = target.equals("inner");
            p.floats = inner ? p.rows.get(8).kids().get(0).kids().get(0) : p.rows.get(1).kids().get(2);
            p.floatsAt = BAR + (inner ? 8 * ROW + 30 : ROW);
            p.floatsTo = inner ? 300 : 30;
            if (!inner) p.rows.get(8).kids().get(0).info.getExtras().remove("AccessibilityNodeInfo.chromeRole");
            p.stand(0);
            JSONObject r = p.type("{\"target\":{\"res_id\":\"" + target + "\"},\"text\":\"Ada\",\"return_tree\":false}");
            assertEquals(target + r, "sent", r.optString("outcome"));
            Node field = inner ? p.floats : p.rows.get(24).kids().get(1);
            assertEquals(target + r, "Ada", String.valueOf(field.info.getText()));
        }
    }

    /** The page is scrolled for the click, so the last tree tells nothing of what the click does. */
    @Test
    public void aClickFarDownThePageIsGivenItsTimeToo() throws Exception {
        for (boolean comes : new boolean[] {true, false}) {
            Page p = new Page(84, 0, ROW, (row, i) -> row.add(node("TextView", "staticText").text("Course " + i).id("c" + i)));
            touches(p);
            PhoneAccessibilityService.instance = p.a.service;
            RpcDispatcher rpc = new RpcDispatcher(p.a.service);
            rpc.dispatch("get_tree", new JSONObject(), deadline(), "test", 0);
            p.did.clear();
            Runnable[] wait = new Runnable[1];
            wait[0] = () -> {
                if (!p.did.contains("tap")) {
                    in(20, wait[0]);
                    return;
                }
                in(1500, () -> {
                    p.rows.get(60).kids().get(0).text("Booked");
                    p.tell();
                });
            };
            if (comes) in(20, wait[0]);
            JSONObject r = rpc.dispatch("click", new JSONObject("{\"res_id\":\"c60\"}"), deadline(), "test", 0);
            assertEquals(p.did + "" + r, "sent", r.optString("outcome"));
            assertEquals(r.toString(), "[show, tap]", p.did.toString());
            assertEquals(r.toString(), comes, r.getJSONObject("screen").toString().contains("Booked"));
            assertEquals(r.toString(), !comes, r.optString("hint").contains("scrolled to the element first"));
            assertFalse(r.toString(), r.has("tree_unchanged"));
        }
    }

    /** The same one phone_scroll at a time: every row is in view between the bars once, and each scroll is worth its call. */
    @Test
    public void onePhoneScrollPassesNothing() throws Exception {
        Page p = planner();
        TreeSet<Integer> seen = new TreeSet<>(p.seen());
        int calls = 0;
        for (int was = 0; seen.size() < 84 && calls < 40; was = p.offset, calls++) {
            JSONObject r = p.scroll("{\"direction\":\"down\"}");
            in(0, () -> { });
            SystemClock.sleep(400);
            hear();
            seen.addAll(p.seen());
            assertEquals("passed a row, " + was + " to " + p.offset + " by " + p.did, seen.size(), (int) seen.last() + 1);
            assertFalse(r.toString(), r.has("rows_skipped"));
        }
        assertEquals(84, seen.size());
        assertTrue("so many calls: " + calls, calls <= 22);
    }

    /** Whatever makes a page go too far: it goes back and reads what was passed, or says between which rows some are missing. */
    @Test
    public void whatAPageJumpedOverIsReadOrNamed() throws Exception {
        Page p = new Page(60, 0, ROW, (row, i) -> row.add(node("TextView", "staticText").text("Row " + i)));
        p.jumpsAt = 1500;
        p.jump = 2200;
        JSONObject r = p.read("{\"max_scrolls\":30,\"max_items\":200}");
        List<String> read = texts(r);
        read.removeIf(t -> !t.startsWith("Row"));
        assertEquals(p.did + read.toString(), 60, read.size());
        assertEquals("Row 59", read.get(59));
        assertTrue(p.did.toString(), p.did.contains("show"));
        assertTrue(r.toString(), r.getBoolean("reached_end"));
        assertFalse(r.toString(), r.getBoolean("truncated") || r.has("rows_skipped"));

        p = new Page(60, 0, ROW, (row, i) -> row.add(node("TextView", "staticText").text("Row " + i)));
        p.jumpsAt = 1500;
        p.jump = 2200;
        p.staysThere = true;
        r = p.read("{\"max_scrolls\":30,\"max_items\":200}");
        assertTrue(r.toString(), r.getBoolean("truncated"));
        assertTrue(r.toString(), r.getBoolean("rows_skipped"));
        JSONArray gaps = r.getJSONArray("skipped_between");
        assertEquals(gaps.toString(), 1, gaps.length());
        read = texts(r);
        int from = read.indexOf(gaps.getJSONArray(0).getString(0));
        assertEquals(gaps + " in " + read, read.get(from + 1), gaps.getJSONArray(0).getString(1));
        assertTrue(read.toString(), read.size() < 60);

        // One scroll says it as well.
        p = new Page(60, 0, ROW, (row, i) -> row.add(node("TextView", "staticText").text("Row " + i)));
        p.jumpsAt = 0;
        p.jump = 2200;
        p.scroll("{}");
        assertTrue("came back to " + p.offset, p.offset <= VIEW - 2 * BAR);
    }

    /** A page that goes on by itself once more rows have come, whenever that is: no row is lost without a word. */
    @Test
    public void aPageThatGoesOnByItselfLosesNoRowUnsaid() throws Exception {
        List<String> bad = new ArrayList<>();
        for (int goesOn : new int[] {1400, 700}) {
            for (int loadsIn : new int[] {0, 60, 200, 300, 450, 700, 1200}) {
                Page p = planner();
                p.loadsIn = loadsIn;
                p.goesOn = goesOn;
                JSONObject r = p.read("{\"max_scrolls\":30,\"max_items\":200}");
                List<String> read = texts(r);
                read.removeIf(t -> !t.startsWith("Course"));
                boolean said = r.getBoolean("truncated") || !r.getBoolean("reached_end");
                List<String> missing = courses();
                missing.removeAll(read);
                if (!said && !read.equals(courses())) bad.add("\n" + goesOn + " after " + loadsIn + " ms: missing " + missing + " of " + read.size() + " " + p.did);
            }
        }
        assertTrue(bad.toString(), bad.isEmpty());
    }

    /** Rows that all say the same are as many as there are. */
    @Test
    public void rowsThatSayTheSameAreCounted() throws Exception {
        for (int batch : new int[] {0, 14}) {
            Page p = new Page(60, batch, ROW, (row, i) -> row.add(node("TextView", "staticText").text("Water the plants"),
                    node("TextView", "staticText").text("done")));
            JSONObject r = p.read("{\"max_scrolls\":30,\"max_items\":200}");
            List<String> read = texts(r);
            read.removeIf(t -> !t.startsWith("Water"));
            assertEquals(batch + p.did.toString(), 60, read.size());
            assertTrue(r.toString(), r.getBoolean("reached_end"));
            assertFalse(r.toString(), r.getBoolean("truncated") || r.has("rows_skipped"));
        }
    }

    /** A row higher than the view fills several screens, and is one row. */
    @Test
    public void rowsHigherThanTheViewAreReadOnce() throws Exception {
        for (int batch : new int[] {0, 3}) {
            Page p = new Page(9, batch, 1700, (row, i) -> {
                for (int k = 0; k < 5; k++) row.add(node("TextView", "staticText").text("Story " + i + ", part " + k));
            });
            JSONObject r = p.read("{\"max_scrolls\":30,\"max_items\":200}");
            String read = String.join("\n", texts(r));
            int at = -1;
            for (int i = 0; i < 9; i++) {
                for (int k = 0; k < 5; k++) {
                    String part = "Story " + i + ", part " + k;
                    assertEquals(part + " in " + read, read.indexOf(part), read.lastIndexOf(part));
                    assertTrue(part + " in " + read, read.indexOf(part) > at);
                    at = read.indexOf(part);
                }
            }
            assertTrue(r.toString(), r.getBoolean("reached_end"));
            assertFalse(r.toString(), r.getBoolean("truncated") || r.has("rows_skipped"));
        }
    }

    /** A list in a page has grown to several times its height: the browser takes it back to the end it knew, and late. */
    @Test
    public void aListInAPageIsReadUpwardsInFull() throws Exception {
        for (int late : new int[] {0, 230, 900}) {
            for (boolean known : new boolean[] {true, false}) {
                Page p = planner(40);
                p.page.info.setClassName("android.view.View");
                p.page.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "genericContainer");
                p.late = late;
                List<String> down = texts(p.a.service.readList(new JSONObject("{\"max_scrolls\":30,\"max_items\":300}"), deadline()));
                assertEquals(late + " " + p.did, 40, courses(down).size());
                // Another list in the window may have told of itself since.
                if (!known) {
                    AccessibilityEvent e = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_SCROLLED);
                    e.setMaxScrollY(500);
                    ReflectionHelpers.setField(android.view.accessibility.AccessibilityRecord.class, e, "mSourceWindowId", p.page.info.getWindowId());
                    p.a.service.onAccessibilityEvent(e);
                } else {
                    // What another window says is nothing to it.
                    AccessibilityEvent e = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_SCROLLED);
                    e.setMaxScrollY(500);
                    ReflectionHelpers.setField(android.view.accessibility.AccessibilityRecord.class, e, "mSourceWindowId", 77);
                    p.a.service.onAccessibilityEvent(e);
                }
                p.did.clear();
                JSONObject r = p.a.service.readList(new JSONObject("{\"direction\":\"up\",\"max_scrolls\":30,\"max_items\":300}"), deadline());
                assertEquals(late + " " + known + " " + p.did, courses(down), courses(texts(r)));
                assertEquals("it is not sent back where that is known to go too far: " + p.did, known, p.did.get(0).equals("show"));
                assertTrue(r.toString(), r.getBoolean("reached_end"));
            }
        }
    }

    private static List<String> courses(List<String> rows) {
        List<String> out = new ArrayList<>();
        for (String s : rows) if (s.startsWith("Course ")) out.add(s);
        return out;
    }

    /** What lies under a bar is there for the browser, and for nobody else. */
    @Test
    public void whatIsFoundIsBroughtOutFromUnderABar() throws Exception {
        for (int i = 8; i < 60; i++) {
            Page p = planner();
            JSONObject r;
            long at;
            int calls = 0;
            // On a machine that is busy one call has too little time for it, and says so.
            do {
                at = SystemClock.uptimeMillis();
                r = p.scroll("{\"until_text\":\"Course " + i + "\",\"exact\":true,\"max_scrolls\":25}");
            } while (++calls < 6 && (r.has("budget_exhausted") || r.getJSONObject("match").has("covered") && SystemClock.uptimeMillis() - at > 9000));
            assertTrue(r.toString(), r.getBoolean("found"));
            assertFalse(r.toString(), r.getJSONObject("match").has("covered"));
            assertTrue("row " + i + " at " + p.offset + " by " + p.did, p.seen().contains(i));
            assertTrue(r.toString(), r.getJSONObject("screen").getString("tree").contains("\"Course " + i + "\""));
        }
    }

    /** Rows, and one button that is fixed on the page. */
    private static Page rows(String fixed, int top, int bottom) {
        Page p = new Page(60, 0, ROW, (row, i) -> row.add(node("TextView", "staticText").text("Row " + i)));
        Node n = node("Button", "button").click().text(fixed);
        p.page.add(n).into(p.page.info.getWindow());
        p.shown(n);
        p.put(n, top, bottom, 600, 800);
        return p;
    }

    /** A button fixed on the page and cut off by the edge: no scroll brings more of it, and it is not covered. */
    @Test
    public void whatIsFixedAndCutOffStaysWhereItIsAndSoDoesThePage() throws Exception {
        for (boolean above : new boolean[] {false, true}) {
            // On the way, at the start and at the end.
            for (int at : above ? new int[] {1500} : new int[] {1500, 0, 99_999}) {
                Page p = rows("Fixed one", above ? -30 : VIEW - 60, above ? 60 : VIEW + 30);
                int y = Math.min(at, p.length() - VIEW);
                p.stand(y);
                p.tell();
                JSONObject r = p.scroll("{\"until_text\":\"Fixed one\"}");
                String said = above + " " + at + " " + p.did + r;
                assertTrue(said, r.getBoolean("found"));
                assertFalse(said, r.getJSONObject("match").has("covered"));
                assertEquals(said, y, p.offset);
                boolean ends = at == 99_999;
                List<String> did = !above ? Arrays.asList("scroll down", "scroll up")
                        : Arrays.asList("scroll up", "scroll up", "scroll down", "scroll down");
                assertEquals(said, ends ? new ArrayList<String>() : did, p.did);
                assertEquals(said, p.did.size(), r.getInt("scrolls"));
                assertEquals(said, ends ? "not_sent" : "sent", r.getString("outcome"));
            }
        }
    }

    /** One that is in a list of the page, but not where that list is: the list is not scrolled for it. */
    @Test
    public void whatIsFixedOutsideOfItsListIsFoundAtOnce() throws Exception {
        for (int at : new int[] {VIEW + 50, -200}) {
            Page p = rows("Fixed one", at, at + 100);
            Node n = p.page.kids().get(p.page.kids().size() - 1);
            p.page.info.setClassName("android.view.View");
            p.page.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "genericContainer");
            n.info.setBoundsInScreen(new Rect(600, at, 800, at + 100));
            n.info.setVisibleToUser(true);
            n.info.getExtras().putBoolean("AccessibilityNodeInfo.offscreen", false);
            JSONObject r = p.scroll("{\"until_text\":\"Fixed one\"}");
            assertTrue(r.toString(), r.getBoolean("found"));
            assertFalse(r.toString(), r.getJSONObject("match").has("covered"));
            assertEquals(r.toString(), new ArrayList<String>(), p.did);
            assertEquals(0, r.getInt("scrolls"));
        }
    }

    /** The head of a section stays at the top until its section starts: it is brought out in full as well. */
    @Test
    public void theHeadOfASectionIsBroughtOutWhereItStarts() throws Exception {
        for (int past : new int[] {200, 500}) {
            Page p = new Page(60, 0, ROW, (row, i) -> row.add(node("TextView", "staticText").text("Row " + i)));
            p.head = node("TextView", "staticText").text("Section");
            p.headAt = 2000;
            p.headStays = -40;
            p.page.add(p.head).into(p.page.info.getWindow());
            p.stand(2000 + past);
            p.tell();
            JSONObject r = p.scroll("{\"until_text\":\"Section\",\"direction\":\"up\"}");
            assertEquals(r.toString(), past < 320 ? Arrays.asList("scroll up") : Arrays.asList("scroll up", "scroll up"), p.did);
            assertFalse(r.toString(), r.getJSONObject("match").has("covered"));
            assertTrue("at " + p.offset, p.headAt - p.offset >= 0);
        }
    }

    /** What lies under a bar is no fixed control because it stays for one scroll, and is covered where the page ends. */
    @Test
    public void whatStaysUnderABarIsStillBroughtOut() throws Exception {
        Page p = new Page(60, 0, ROW, (row, i) -> row.add(node("TextView", "staticText").text("Row " + i)));
        p.head = node("TextView", "staticText").text("Section");
        p.headAt = 2000;
        p.page.add(p.head).into(p.page.info.getWindow());
        p.stand(0);
        p.scroll("{}"); // now its bars are known
        p.stand(2400);
        p.tell();
        JSONObject r = p.scroll("{\"until_text\":\"Section\",\"direction\":\"up\"}");
        assertEquals(r.toString(), Arrays.asList("scroll up", "scroll up"), p.did);
        assertFalse(r.toString(), r.getJSONObject("match").has("covered"));
        assertTrue("at " + p.offset, p.headAt - p.offset >= BAR);

        int end = p.length() - VIEW;
        p.stand(end);
        p.put(p.more, VIEW - 130, VIEW - 20, 0, 1000);
        p.tell();
        r = p.scroll("{\"until_text\":\"Loading more\"}");
        assertTrue(r.toString() + p.did, r.getJSONObject("match").getBoolean("covered"));
        assertEquals(end, p.offset);
    }

    /** Thirty fields, and one kept beside the page as a trap for those that fill in everything. */
    private static Page form() {
        return new Page(30, 0, ROW, (row, i) -> {
            row.add(node("TextView", "staticText").text("Field " + i),
                    node("EditText", "textField").edit().click().id("f" + i).hint(i % 2 == 0 ? "e.g. " + i : "optional"));
            if (i == 29) row.add(node("EditText", "textField").edit().click().id("trap"), node("Button", "button").click().desc("Send"));
        });
    }

    /** The keyboard takes half of a page, and the next field of a form lies under it: the call goes there by itself. */
    @Test
    public void aFieldOutOfViewIsReached() throws Exception {
        for (String target : new String[] {"\"res_id\":\"f24\"", "\"hint\":\"e.g. 24\""}) {
            Page p = form();
            JSONObject r = p.type("{\"target\":{" + target + "},\"text\":\"Ada\",\"return_tree\":false}");
            assertEquals(r + " " + p.did, "sent", r.optString("outcome"));
            assertEquals("Ada", p.rows.get(24).kids().get(1).info.getText().toString());
            assertEquals("asked once", 1, java.util.Collections.frequency(p.did, "show"));
            // And back up, to one that was passed.
            r = p.type("{\"target\":{\"res_id\":\"f2\"},\"text\":\"Ben\",\"return_tree\":false}");
            assertEquals(r + " " + p.did, "Ben", String.valueOf(p.rows.get(2).kids().get(1).info.getText()));
        }
        // One that made room for the keyboard a moment ago goes to its end first.
        Page p = form();
        p.astray = true;
        assertEquals("sent", p.type("{\"target\":{\"res_id\":\"f14\"},\"text\":\"Cy\",\"return_tree\":false}").optString("outcome"));
        assertEquals("" + p.did, 2, java.util.Collections.frequency(p.did, "show"));
        assertEquals("Cy", String.valueOf(p.rows.get(14).kids().get(1).info.getText()));

        p = form();
        List<String> did = p.did;
        ReflectionHelpers.setField(shadowOf(p.a.service), "gesturesDispatched", new ArrayList<ShadowAccessibilityService.GestureDispatch>() {
            @Override
            public boolean add(ShadowAccessibilityService.GestureDispatch d) {
                did.add("tap");
                d.callback().onCompleted(d.description());
                return super.add(d);
            }
        });
        p.a.service.click(new JSONObject("{\"desc\":\"Send\",\"return_tree\":false}"));
        assertEquals(Arrays.asList("show", "tap"), p.did);
        assertTrue("" + p.offset, p.offset > 2000);
    }

    private static int idIn(Page p, String line) throws Exception {
        String tree = p.a.service.getTree(new JSONObject()).getJSONObject("screen").getString("tree");
        for (String l : tree.split("\n")) if (l.contains(line)) return Integer.parseInt(l.trim().replaceAll("^\\[(\\d+)\\].*", "$1"));
        throw new AssertionError(line + " is not in " + tree);
    }

    /** Lines that load late push a row out of view between the look and the click: the click brings it back. */
    @Test
    public void aNodeThatThePageMovedOutOfViewIsBroughtBack() throws Exception {
        for (int moved : new int[] {0, 3000}) {
            Page p = form();
            touches(p);
            p.stand(1500);
            int id = idIn(p, "#f12");
            p.stand(moved);
            p.did.clear();
            JSONObject r = p.a.service.click(new JSONObject("{\"node_id\":" + id + ",\"return_tree\":false}"));
            assertEquals(r.toString(), "sent", r.getString("outcome"));
            assertTrue(r.toString(), r.getBoolean("scrolled_into_view"));
            assertEquals(Arrays.asList("show", "tap"), p.did);
            assertTrue(p.seen().toString(), p.seen().contains(12));
            p.stand(moved);
            r = p.type("{\"node_id\":" + id + ",\"text\":\"Ada\",\"return_tree\":false}");
            assertTrue(r.toString(), r.getBoolean("scrolled_into_view") && r.getString("outcome").equals("sent"));
            assertEquals("Ada", String.valueOf(p.rows.get(12).kids().get(1).info.getText()));
            // In view, nothing is scrolled and nothing is said.
            r = p.a.service.click(new JSONObject("{\"node_id\":" + idIn(p, "#f12") + ",\"return_tree\":false}"));
            assertFalse(r.toString(), r.has("scrolled_into_view"));
        }
    }

    /** A page draws itself anew just when the click is on its way: the button is another node then. */
    @Test
    public void aClickBySelectorGoesToTheButtonThatTookThePlace() throws Exception {
        for (boolean byId : new boolean[] {false, true}) {
            A11y a = new A11y();
            List<String> did = new ArrayList<>();
            Node page = node("FrameLayout", null), old = node("Button", null).click().text("Next month"), now = node("Button", null).click().text("Next month");
            shadowOf(old.info).setOnPerformActionListener((action, args) -> {
                did.add("old");
                old.invisible();
                page.add(now).into(a.service.getWindows().get(0));
                return false;
            });
            shadowOf(now.info).setOnPerformActionListener((action, args) -> did.add("new"));
            a.app("Calendar", page.add(old));
            String tree = a.service.getTree(new JSONObject()).getJSONObject("screen").getString("tree");
            String target = byId ? "\"node_id\":" + tree.replaceAll("(?s).*\\[(\\d+)\\] Button.*", "$1") : "\"text\":\"Next month\"";
            try {
                JSONObject out = a.service.click(new JSONObject("{" + target + ",\"return_tree\":false}"));
                assertEquals(out.toString(), "sent", out.getString("outcome"));
                assertFalse("an id is of one node", byId);
            } catch (BridgeException e) {
                assertEquals("stale_node", e.code);
                assertTrue(e.getMessage(), byId);
            }
            assertEquals(byId ? Arrays.asList("old") : Arrays.asList("old", "new"), did);
        }
    }

    private static void touches(Page p) {
        ReflectionHelpers.setField(shadowOf(p.a.service), "gesturesDispatched", new ArrayList<ShadowAccessibilityService.GestureDispatch>() {
            @Override
            public boolean add(ShadowAccessibilityService.GestureDispatch d) {
                p.did.add("tap");
                d.callback().onCompleted(d.description());
                return super.add(d);
            }
        });
    }

    /** What is something else by now is not scrolled to, and what the page keeps out of view stays a stale node. */
    @Test
    public void onlyTheSameNodeIsBroughtBack() throws Exception {
        for (String kind : new String[] {"other", "closed", "folded", "hidden", "app"}) {
            Page p = form();
            touches(p);
            if (kind.equals("hidden")) p.put(p.layer.text("Closed").click(), 300, 400, 0, 1000);
            else p.stand(3000);
            Node send = kind.equals("app") ? node("Button", null).click().desc("Send") : p.rows.get(29).kids().get(3);
            if (kind.equals("app")) p.a.clear().app("Mail", node("FrameLayout", null).add(send));
            int id = idIn(p, kind.equals("hidden") ? "Closed" : kind.equals("folded") ? "#f27" : "\"Send\"");
            if (kind.equals("folded")) p.closed = 27;
            p.stand(0);
            if (kind.equals("app")) send.invisible();
            if (kind.equals("other")) send.desc("Delete all");
            if (kind.equals("closed")) p.staysThere = true;
            p.did.clear();
            try {
                org.junit.Assert.fail(kind + p.a.service.click(new JSONObject("{\"node_id\":" + id + "}")));
            } catch (BridgeException e) {
                JSONObject r = e.toJson(true);
                assertEquals(kind, "stale_node", r.getString("error_code"));
                assertEquals(r.toString(), !kind.equals("other"), r.getString("error").contains("no longer visible"));
                // A scroll that went out is said, though the click did not.
                boolean scrolled = kind.equals("hidden") || kind.equals("folded");
                assertEquals(r.toString(), scrolled ? "sent" : "not_sent", r.getString("outcome"));
                assertEquals(r.toString(), scrolled, r.has("scrolled_into_view") && r.getString("error").contains("visible. Only the page was scrolled"));
            }
            assertEquals(kind, kind.equals("closed") || kind.equals("folded") ? Arrays.asList("show") : kind.equals("hidden") ? Arrays.asList("show", "show") : new ArrayList<String>(), p.did);
        }
    }

    /** Nothing is scrolled for what cannot be meant: a trap, one of several, a text, and nothing at all. */
    @Test
    public void whatIsKeptOutOfSightIsNotReached() throws Exception {
        for (String target : new String[] {"\"res_id\":\"trap\"", "\"hint\":\"optional\",\"within\":{\"text\":\"Field 29\"}",
                "\"res_id\":\"f99\"", "\"text\":\"Field 24\""}) {
            Page p = form();
            Node trap = p.rows.get(29).kids().get(2);
            trap.info.getExtras().putInt(WebScroll.LEFT, -9000);
            trap.info.getExtras().putInt(WebScroll.RIGHT, -8000);
            try {
                org.junit.Assert.fail(target + p.type("{\"target\":{" + target + "},\"text\":\"x\"}"));
            } catch (BridgeException e) {
                assertEquals(target, "no_match", e.code);
            }
            assertEquals(target, new ArrayList<String>(), p.did);
        }
        // Several have the hint; those in view are what is told apart, not those out of it.
        Page p = form();
        p.stand(2000);
        for (int i = 1; i < 30; i += 2) if (p.rows.get(i).kids().get(1).info.isVisibleToUser()) p.rows.get(i).kids().get(1).hint("");
        try {
            org.junit.Assert.fail("" + p.type("{\"target\":{\"hint\":\"optional\"},\"text\":\"x\"}"));
        } catch (BridgeException e) {
            assertEquals("no_match", e.code);
        }
        assertEquals(new ArrayList<String>(), p.did);
    }

    /** A page has nothing in it for a moment when its view gets another size: a search waits until it is back. */
    @Test
    public void aSearchWaitsForAPageThatIsEmptyForAMoment() throws Exception {
        for (int backIn : new int[] {500, -1}) {
            Page p = form();
            List<AccessibilityNodeInfo> live = ReflectionHelpers.getField(shadowOf(p.page.info), "children");
            List<AccessibilityNodeInfo> all = new ArrayList<>(live);
            live.clear();
            if (backIn > 0) in(backIn, () -> live.addAll(all));
            long t = SystemClock.uptimeMillis();
            String type = "{\"target\":{\"res_id\":\"f3\"},\"text\":\"Ada\",\"return_tree\":false}";
            if (backIn > 0) {
                JSONObject r = p.type(type);
                assertEquals(r.toString(), "Ada", String.valueOf(p.rows.get(3).kids().get(1).info.getText()));
                continue;
            }
            for (int most : new int[] {1700, 500}) {
                try {
                    org.junit.Assert.fail(p.type(type).toString());
                } catch (BridgeException e) {
                    assertEquals("no_match", e.code);
                }
                long took = SystemClock.uptimeMillis() - t;
                assertTrue("a page that stays empty is waited for once, " + took, took < most);
                t = SystemClock.uptimeMillis();
            }
        }
    }

    /** A browser makes the nodes of a page that has long been open only once it is asked for them. */
    @Test
    public void aFirstLookWaitsForTheBrowserToMakeThePage() throws Exception {
        JSONObject wait = new JSONObject("{\"text\":\"Field 1\",\"exact\":true,\"timeout_ms\":0}");
        for (String first : new String[] {"tree", "bar", "wait", "gone", "never"}) {
            Page p = form();
            List<AccessibilityNodeInfo> live = ReflectionHelpers.getField(shadowOf(p.page.info), "children");
            List<AccessibilityNodeInfo> all = new ArrayList<>(live);
            // A browser has more around the page than an app that is one.
            for (int i = 0; first.equals("bar") && i < 7; i++) p.root.add(node("Button", null).click().text("Tab " + i)).into(p.a.service.getWindows().get(0));
            // The page has long been open: nothing that has just happened makes the call wait.
            p.a.service.getTree(new JSONObject());
            ShadowSystemClock.advanceBy(Duration.ofSeconds(5));
            live.clear();
            if (!first.equals("never")) in(200, () -> live.addAll(all));
            long t = SystemClock.uptimeMillis();
            if (first.equals("tree") || first.equals("bar")) {
                String tree = p.a.service.getTree(new JSONObject()).getJSONObject("screen").getString("tree");
                assertTrue(tree, tree.contains("Field 1\"") && tree.contains("Field 6\""));
            } else if (first.equals("wait")) {
                assertTrue(p.a.service.waitFor(wait, deadline()).getBoolean("matched"));
            } else if (first.equals("gone")) {
                assertFalse(p.a.service.waitFor(new JSONObject(wait.toString()).put("gone", true), deadline()).getBoolean("matched"));
            } else {
                for (int[] took : new int[][] {{900, 3000}, {0, 900}, {0, 900}}) {
                    assertEquals(1, p.a.service.getTree(new JSONObject()).getJSONObject("screen").getInt("node_count"));
                    long ms = SystemClock.uptimeMillis() - t;
                    assertTrue("a page that stays empty is waited for once, " + ms, ms >= took[0] && ms < took[1]);
                    t = SystemClock.uptimeMillis();
                }
                continue;
            }
            long ms = SystemClock.uptimeMillis() - t;
            assertTrue(first + " " + ms, ms >= 200);
        }
        // Without a web page, or without a wait, a short tree is answered at once.
        for (String settle : new String[] {"{}", "{\"settle\":\"none\"}"}) {
            Page p = form();
            if (settle.equals("{}")) {
                p.a.clear().app("Small", node("FrameLayout", null).add(node("TextView", null).text("Hello"), node("Button", null).text("Ok").click()));
            } else {
                ReflectionHelpers.<List<?>>getField(shadowOf(p.page.info), "children").clear();
            }
            long t = SystemClock.uptimeMillis();
            p.a.service.getTree(new JSONObject(settle));
            assertTrue(settle + (SystemClock.uptimeMillis() - t), SystemClock.uptimeMillis() - t < 900);
        }
    }

    /** A page that comes back and is empty again at the next look: a wait looks once more after its end, not for as long as that goes on. */
    @Test
    public void aWaitEndsThoughThePageComesAndGoes() throws Exception {
        for (String wait : new String[] {"\"text\":\"Field 1\",\"timeout_ms\":0", "\"text\":\"Field 1\",\"gone\":true,\"timeout_ms\":0",
                "\"text_gone\":\"Field 1\",\"timeout_ms\":0", "\"text\":\"Field 1\",\"gone\":true,\"timeout_ms\":2000"}) {
            Page p = form();
            List<AccessibilityNodeInfo> live = ReflectionHelpers.getField(shadowOf(p.page.info), "children");
            List<AccessibilityNodeInfo> all = new ArrayList<>(live);
            p.a.service.getTree(new JSONObject());
            ShadowSystemClock.advanceBy(Duration.ofSeconds(5));
            int[] looks = {0};
            // Every search reads the text of the window's root first.
            p.root.info.setText(new CharSequence() {
                @Override public int length() { return 0; }
                @Override public char charAt(int i) { throw new IndexOutOfBoundsException(); }
                @Override public CharSequence subSequence(int from, int to) { return ""; }
                @Override public String toString() {
                    synchronized (later) {
                        if (live.isEmpty() || looks[0] > 20) return "";
                        looks[0]++;
                        live.clear();
                        in(400, () -> live.addAll(all));
                    }
                    return "";
                }
            });
            JSONObject r = p.a.service.waitFor(new JSONObject("{" + wait + ",\"return_tree\":false}"), deadline());
            assertTrue(wait + looks[0] + r, looks[0] >= 2 && looks[0] < 10);
            // Until then a page that shows nothing is no proof that something is gone.
            int least = wait.endsWith("2000") ? 2000 : 300;
            assertTrue(wait + r, r.getLong("waited_ms") >= least && r.getLong("waited_ms") < least + 1500);
        }
    }

    /** A node that the page has out of view is brought back only for a call that names its window, or none. */
    @Test
    public void nothingIsScrolledInAWindowTheCallDoesNotName() throws Exception {
        Page p = form();
        touches(p);
        AccessibilityWindowInfo beside = p.a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Notes", new Rect(1000, 0, 1080, VIEW),
                Node.of("com.example.notes", "android.widget.FrameLayout", 1000, 0, 1080, VIEW));
        int own = p.root.info.getWindowId();
        p.stand(1500);
        String tree = p.a.service.getTree(new JSONObject().put("window", own)).getJSONObject("screen").getString("tree");
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\[(\\d+)\\][^\\n]*#f12 ").matcher(tree);
        assertTrue(tree, m.find());
        JSONObject click = new JSONObject().put("node_id", Integer.parseInt(m.group(1))).put("return_tree", false);
        p.stand(0);
        p.did.clear();
        BridgeException e = org.junit.Assert.assertThrows(BridgeException.class,
                () -> p.a.service.click(new JSONObject(click.toString()).put("window", beside.getId())));
        assertEquals("stale_node not_sent", e.code + " " + e.outcome);
        assertEquals(new ArrayList<String>(), p.did);
        assertEquals("sent", p.a.service.click(click.put("window", own)).getString("outcome"));
        assertEquals(Arrays.asList("show", "tap"), p.did);
    }

    /** A list of an app: ten rows of forty in view, numbered or not. */
    private static final class Rows {
        final A11y a = new A11y();
        final Node list = node("androidx.recyclerview.widget.RecyclerView", null).scroll();
        final List<String> did = new ArrayList<>();
        int first, jumpsAt, jump;
        boolean numbered, stays;

        Rows(boolean numbered) {
            this.numbered = numbered;
            shadowOf(list.info).setOnPerformActionListener((action, args) -> {
                boolean down = action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD;
                did.add(down ? "down" : "up");
                if (!down && stays) return false;
                int to = first + (down ? 8 : -8);
                if (down && first == jumpsAt) {
                    to += jump;
                    jumpsAt = -1;
                }
                stand(Math.max(0, Math.min(30, to)));
                return true;
            });
            stand(0);
            Node root = node("FrameLayout", null).add(list);
            AccessibilityWindowInfo w = a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Rows", new Rect(0, 0, 1000, VIEW), root);
            shadowOf(w).setActive(true);
            shadowOf(w).setFocused(true);
            shadowOf(a.service).setRootInActiveWindow(root.info);
        }

        private void stand(int at) {
            first = at;
            List<AccessibilityNodeInfo> old = ReflectionHelpers.getField(shadowOf(list.info), "children");
            if (old != null) old.clear();
            for (int i = 0; i < 10; i++) {
                Node row = Node.of(APP, "android.widget.TextView", 0, i * 120, 1000, i * 120 + 120).text("Row " + (at + i));
                if (numbered) row.info.setCollectionItemInfo(AccessibilityNodeInfo.CollectionItemInfo.obtain(at + i, 1, 0, 1, false));
                list.add(row);
                if (list.info.getWindow() != null) row.into(list.info.getWindow());
            }
            if (numbered) list.info.setCollectionInfo(AccessibilityNodeInfo.CollectionInfo.obtain(40, 1, false));
            list.info.removeAction(AccessibilityAction.ACTION_SCROLL_FORWARD);
            list.info.removeAction(AccessibilityAction.ACTION_SCROLL_BACKWARD);
            if (at < 30) list.info.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD);
            if (at > 0) list.info.addAction(AccessibilityAction.ACTION_SCROLL_BACKWARD);
        }
    }

    /** Two screens with no row in common: the list goes back once to look, and where it does not the answer says so. */
    @Test
    public void aListThatJumpsIsReadBetweenItsScreens() throws Exception {
        List<String> all = new ArrayList<>();
        for (int i = 0; i < 40; i++) all.add("Row " + i);
        for (boolean numbered : new boolean[] {true, false}) {
            Rows p = new Rows(numbered);
            p.jumpsAt = -1;
            JSONObject r = p.a.service.readList(new JSONObject("{\"max_scrolls\":30}"), deadline());
            assertEquals(numbered + p.did.toString(), all, texts(r));
            assertFalse("it goes back only where it must: " + p.did, p.did.contains("up"));

            p = new Rows(numbered);
            p.jumpsAt = 8;
            p.jump = 5;
            r = p.a.service.readList(new JSONObject("{\"max_scrolls\":30}"), deadline());
            assertEquals(numbered + p.did.toString(), all, texts(r));
            assertTrue(r.toString(), r.getBoolean("reached_end"));
            assertFalse(r.toString(), r.getBoolean("truncated") || r.has("rows_skipped"));

            p = new Rows(numbered);
            p.jumpsAt = 8;
            p.jump = 5;
            p.stays = true;
            r = p.a.service.readList(new JSONObject("{\"max_scrolls\":30}"), deadline());
            assertEquals(numbered + p.did.toString(), 37, r.getInt("count"));
            assertTrue(r.toString(), r.getBoolean("truncated"));
            assertEquals(r.toString(), "[[\"Row 17\",\"Row 21\"]]", r.getJSONArray("skipped_between").toString());
        }
    }

    /** A list that goes on by a whole view and keeps the view of a row; numbered or not, it says that it has rows. */
    private static final class Kept {
        final A11y a = new A11y();
        final Node list = node("android.view.View", null).scroll();
        final List<Node> rows = new ArrayList<>();
        final int high;
        int offset;

        /** @param titled each row holds its text in its upper half, as "title" */
        Kept(int high, boolean titled, String... texts) {
            this.high = high;
            for (String s : texts) {
                Node row = node(titled ? "LinearLayout" : "TextView", null);
                if (titled) {
                    row.add(node("TextView", null).text(s).id(APP + ":id/title"));
                    row.info.setCollectionItemInfo(AccessibilityNodeInfo.CollectionItemInfo.obtain(rows.size(), 1, 0, 1, false));
                } else {
                    row.text(s);
                }
                rows.add(row);
            }
            list.info.setCollectionInfo(AccessibilityNodeInfo.CollectionInfo.obtain(rows.size(), 1, false));
            shadowOf(list.info).setOnPerformActionListener((action, args) -> {
                int to = Math.max(0, Math.min(rows.size() * high - VIEW, offset + (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ? VIEW : -VIEW)));
                if (to == offset) return false;
                stand(to);
                return true;
            });
            stand(0);
            Node root = node("FrameLayout", null).add(list);
            AccessibilityWindowInfo w = a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Rows", new Rect(0, 0, 1000, VIEW), root);
            shadowOf(w).setActive(true);
            shadowOf(w).setFocused(true);
            shadowOf(a.service).setRootInActiveWindow(root.info);
        }

        private void stand(int at) {
            offset = at;
            List<AccessibilityNodeInfo> old = ReflectionHelpers.getField(shadowOf(list.info), "children");
            if (old != null) old.clear();
            for (int i = 0; i < rows.size(); i++) {
                Node row = rows.get(i);
                int top = i * high - at;
                if (!show(row, top, top + high)) continue;
                for (Node title : row.kids()) show(title, top, top + high / 2);
                list.add(row);
                if (list.info.getWindow() != null) row.into(list.info.getWindow());
            }
            list.info.removeAction(AccessibilityAction.ACTION_SCROLL_FORWARD);
            list.info.removeAction(AccessibilityAction.ACTION_SCROLL_BACKWARD);
            if (at < rows.size() * high - VIEW) list.info.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD);
            if (at > 0) list.info.addAction(AccessibilityAction.ACTION_SCROLL_BACKWARD);
        }

        private static boolean show(Node n, int top, int bottom) {
            boolean in = bottom > 0 && top < VIEW;
            n.info.setBoundsInScreen(in ? new Rect(0, Math.max(0, top), 1000, Math.min(VIEW, bottom)) : new Rect());
            n.info.setVisibleToUser(in);
            return in;
        }

        /** What is read, which has to end by itself. */
        List<String> read(String args) throws Exception {
            JSONObject r = a.service.readList(new JSONObject(args), SystemClock.uptimeMillis() + 45_000);
            assertEquals(r.toString(), "end", r.getString("stopped_by"));
            assertTrue(r.toString(), r.getBoolean("reached_end"));
            return texts(r);
        }
    }

    /** All apps in Settings, a list of Compose: two of the same name and size stand below each other, and no row has a number. */
    @Test
    public void appsOfOneNameInAListWithoutNumbers() throws Exception {
        for (int twin : new int[] {22, 21, 10, 9, 0}) {
            String[] apps = new String[24];
            for (int i = 0; i < apps.length; i++) apps[i] = i == twin || i == twin + 1 ? "Lab, 94 kB" : "App " + i;
            for (String dir : new String[] {"down", "up"}) {
                Kept k = new Kept(110, false, apps);
                if (dir.equals("up")) k.stand(apps.length * 110 - VIEW);
                assertEquals(twin + " " + dir, Arrays.asList(apps), k.read("{\"direction\":\"" + dir + "\"}"));
            }
        }
    }

    /** What item_res_id names has no number, and two screens may share no whole one of them: the same title is another row then. */
    @Test
    public void titlesThatSayTheSameOnScreensThatShareNone() throws Exception {
        String[] mails = {"Ann", "Bob", "Cem", "Ann", "Ann", "Ann", "Ann", "Eva", "Bob", "Bob", "Bob", "Dia", "Bob", "Ann", "Ann"};
        assertEquals(Arrays.asList(mails), new Kept(240, true, mails).read("{\"item_res_id\":\"title\"}"));
    }

    /** The last row says something else at each look, as a clock does: the list has ended all the same. */
    @Test
    public void aRowThatTicksAtTheEndIsNoProgress() throws Exception {
        String[] rows = new String[24];
        for (int i = 0; i < rows.length; i++) rows[i] = "Row " + i;
        Kept k = new Kept(110, false, rows);
        int[] n = {0};
        Runnable[] tick = new Runnable[1];
        tick[0] = () -> {
            k.rows.get(23).text("Synced " + ++n[0] + " s ago");
            in(500, tick[0]);
        };
        tick[0].run();
        List<String> all = k.read("{}");
        assertEquals(Arrays.asList(rows).subList(0, 23), all.subList(0, 23));
        assertTrue(all.toString(), all.size() < 29);
    }

    /** A list that does not number its rows, as Compose's: the row cut off by its edge is seen again when it went a whole view on. */
    @Test
    public void aRowCutOffByTheEdgeJoinsTwoScreens() {
        for (boolean down : new boolean[] {true, false}) {
            for (String then : new String[] {"on", "less", "stays", "gone", "another", "too far"}) {
                Node list = Node.of(APP, "android.view.View", 0, 200, 1000, 1200).scroll();
                new A11y().window(AccessibilityWindowInfo.TYPE_APPLICATION, "Rows", new Rect(0, 0, 1000, VIEW), list);
                Node[] rows = new Node[6];
                for (int i = 0; i < 6; i++) {
                    // The last one that way is cut off: a part of it is in view, but not what it says.
                    int top = down ? 200 + i * 190 : 1010 - i * 190, bottom = top + 190;
                    rows[i] = Node.of(APP, "android.view.View", 0, Math.max(200, top), 1000, Math.min(1200, bottom));
                    Node text = Node.of(APP, "android.widget.TextView", 0, top, 1000, bottom).text("Row " + i);
                    text.info.setVisibleToUser(i < 5);
                    list.add(rows[i].add(text));
                    if (i == 5) rows[i].add(Node.of(APP, "android.widget.TextView", 0, top, 1000, bottom).text("120 kB"));
                }
                LastSeen seen = LastSeen.of(list.info, down ? "down" : "up");
                List<AccessibilityNodeInfo> marks = ReflectionHelpers.getField(seen, "marks");
                AccessibilityNodeInfo cut = marks.get(0);
                assertEquals("three of them", 3, marks.size());
                for (AccessibilityNodeInfo n : marks) if (n == cut ? then.equals("gone") : !then.equals("stays")) n.setBoundsInScreen(new Rect());
                if (!then.equals("stays") && !then.equals("gone")) cut.setBoundsInScreen(new Rect(0, down ? 200 : 1010, 1000, down ? 390 : 1200));
                if (then.equals("another") || then.equals("less")) {
                    ((List<?>) ReflectionHelpers.getField(shadowOf(cut), "children")).clear();
                    shadowOf(cut).addChild(Node.of(APP, "android.widget.TextView", 0, 0, 1000, 20).text(then.equals("less") ? "Row 5" : "Row 17").info);
                }
                if (then.equals("too far")) cut.setBoundsInScreen(new Rect(0, down ? 100 : 1210, 1000, down ? 140 : 1390));
                if (then.equals("on")) shadowOf(cut).addChild(Node.of(APP, "android.widget.TextView", 0, 0, 1000, 20).text("in view only now").info);
                assertEquals(down + " " + then, then.equals("on") || then.equals("less") ? ListMerge.JOINED : ListMerge.UNKNOWN, seen.look());
            }
        }
    }
}
