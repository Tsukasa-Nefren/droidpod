package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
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
 * A web page that scrolls as a whole: how far one phone_scroll brings it, on a phone with three pixels to the point,
 * and what counts as text of the page.
 */
@RunWith(RobolectricTestRunner.class)
@Config(qualifiers = "xxhdpi", shadows = WebPageScrollTest.Live.class)
public class WebPageScrollTest {
    private static final String APP = "com.example.browser";
    private static final int VIEW = 1200, ROW = 100;
    private Thread ticker;
    private volatile boolean ticking;
    /** What the browser says later, and when. */
    private static Runnable later;
    private static long laterAt;

    /** A sleep moves the clock at once, so whoever looks at a node hears first what is due. */
    /** The page in another window that scrolls all the time, or null. */
    private static A11y beside;
    private static long besideAt;

    private static synchronized void hear() {
        if (beside != null && SystemClock.uptimeMillis() >= besideAt) {
            besideAt = SystemClock.uptimeMillis() + 50;
            AccessibilityEvent e = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_SCROLLED);
            e.setMaxScrollY(500);
            ReflectionHelpers.setField(android.view.accessibility.AccessibilityRecord.class, e, "mSourceWindowId", 77);
            beside.service.onAccessibilityEvent(e);
        }
        Runnable say = later;
        if (say == null || SystemClock.uptimeMillis() < laterAt) return;
        later = null;
        say.run();
    }

    private static synchronized void sayLater(Runnable say, int ms) {
        laterAt = SystemClock.uptimeMillis() + ms;
        later = say;
    }

    @Before
    public void freshInstall() {
        TestApp.reset();
        A11y.reset();
        Live.rows.clear();
        sayLater(null, 0);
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

    /** Robolectric hands out copies of nodes; here a copy of a row is read anew, by its text. */
    @Implements(AccessibilityNodeInfo.class)
    public static final class Live extends ShadowAccessibilityNodeInfo {
        static final Map<String, Node> rows = new HashMap<>();
        static final java.util.concurrent.atomic.AtomicInteger asked = new java.util.concurrent.atomic.AtomicInteger();
        @RealObject private AccessibilityNodeInfo copy;

        @Implementation
        @Override
        protected AccessibilityNodeInfo getChild(int index) {
            asked.incrementAndGet();
            return super.getChild(index);
        }

        @Implementation
        protected boolean refresh() {
            hear();
            Node row = rows.get(String.valueOf(copy.getText() != null ? copy.getText() : copy.getViewIdResourceName()));
            if (row == null) return true;
            Rect b = new Rect();
            row.info.getBoundsInScreen(b);
            copy.setBoundsInScreen(b);
            copy.setVisibleToUser(row.info.isVisibleToUser());
            if (copy.getText() == null) copy.setText(row.info.getText());
            copy.getExtras().putAll(row.info.getExtras());
            ReflectionHelpers.setField(this, "children", ReflectionHelpers.getField(shadowOf(row.info), "children"));
            return true;
        }
    }

    private static Node node(String cls, int l, int t, int r, int b, String role) {
        Node n = Node.of(APP, cls, l, t, r, b);
        if (role != null) n.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", role);
        return n;
    }

    /** A page as Chromium scrolls it: by a share of the view that shrinks with the density, from where it last read it. */
    private static final class Page {
        final A11y a = new A11y();
        final Node page = node("android.webkit.WebView", 0, 0, 1000, VIEW, "rootWebArea").scroll().text("Orders");
        final Node root = node("android.widget.FrameLayout", 0, 0, 1000, VIEW, null);
        final List<Node> rows = new ArrayList<>();
        final List<String> did = new ArrayList<>();
        int offset;
        /** Where the browser starts the next scroll from; it is late when it says so only after a while. */
        int known;
        boolean late;
        int lateBy = 200;
        /** The height of the second row. */
        int tall = ROW;
        Runnable then = () -> { };
        /** The outer parts of the page, each as high as the view: the rows run out of them. */
        final List<Node> frames = new ArrayList<>();
        /** How the browser gives the bounds of what is above the view: cut off at both ends, or only at the upper one. */
        boolean cutsBoth = true;
        /** The browser says which window's page it speaks of. */
        boolean named;

        Page(int count) {
            this(count, 0);
        }

        Page(int count, int frameCount) {
            for (int i = 0; i < frameCount; i++) {
                Node frame = node("android.view.View", 0, 0, 1000, VIEW, "genericContainer").id("frame" + i);
                frames.add(frame);
                Live.rows.put(frame.info.getViewIdResourceName(), frame);
            }
            for (int i = 0; i < count; i++) {
                Node row = node("android.widget.TextView", 0, 0, 1000, ROW, "staticText").text("Row " + i);
                rows.add(row);
                Live.rows.put("Row " + i, row);
            }
            for (int id : new int[] {android.R.id.accessibilityActionScrollDown, android.R.id.accessibilityActionScrollUp,
                    android.R.id.accessibilityActionPageDown, android.R.id.accessibilityActionPageUp}) {
                page.info.addAction(new AccessibilityAction(id, null));
            }
            shadowOf(page.info).setOnPerformActionListener((action, args) -> {
                boolean whole = action == android.R.id.accessibilityActionPageDown || action == android.R.id.accessibilityActionPageUp;
                boolean down = action == android.R.id.accessibilityActionPageDown || action == android.R.id.accessibilityActionScrollDown;
                did.add((whole ? "page " : "scroll ") + (down ? "down" : "up"));
                float density = RuntimeEnvironment.getApplication().getResources().getDisplayMetrics().density;
                int by = Math.round(VIEW * (whole ? 1 : .8f) / density);
                standAt(Math.max(0, Math.min(known + (down ? by : -by), length() - VIEW)));
                if (late) {
                    sayLater(this::tell, lateBy);
                } else {
                    tell();
                }
                then.run();
                return true;
            });
            standAt(0);
            known = 0;
            Node in = page;
            for (Node frame : frames) {
                in.add(frame);
                in = frame;
            }
            in.add(rows.toArray(new Node[0]));
            // A place for dialogs, as most of such pages have at their end.
            if (!frames.isEmpty()) frames.get(0).add(node("android.view.View", 0, 0, 0, 0, "genericContainer"));
            root.add(page);
            AccessibilityWindowInfo w = a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Browser", new Rect(0, 0, 1000, VIEW), root);
            shadowOf(w).setActive(true);
            shadowOf(w).setFocused(true);
            shadowOf(a.service).setRootInActiveWindow(root.info);
        }

        void tell() {
            known = offset;
            AccessibilityEvent e = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_SCROLLED);
            e.setScrollY(offset);
            e.setMaxScrollY(length() - VIEW);
            if (named) {
                e.setClassName("android.webkit.WebView");
                ReflectionHelpers.setField(android.view.accessibility.AccessibilityRecord.class, e, "mSourceWindowId", a.service.getWindows().get(0).getId());
            }
            a.service.onAccessibilityEvent(e);
        }

        private int length() {
            return rows.size() * ROW + tall - ROW;
        }

        void standAt(int y) {
            offset = y;
            for (Node frame : frames) {
                Rect b = new Rect(0, 0, 1000, cutsBoth ? Math.max(0, VIEW - y) : VIEW - y);
                frame.info.setBoundsInScreen(b);
                frame.info.setVisibleToUser(y < VIEW);
                if (y > 0) frame.info.getExtras().putInt("AccessibilityNodeInfo.unclippedTop", -y);
                else frame.info.getExtras().remove("AccessibilityNodeInfo.unclippedTop");
                if (cutsBoth) frame.info.getExtras().putInt("AccessibilityNodeInfo.unclippedBottom", VIEW - y);
                else frame.info.getExtras().remove("AccessibilityNodeInfo.unclippedBottom");
            }
            for (int i = 0; i < rows.size(); i++) {
                int top = i * ROW - y + (i > 1 ? tall - ROW : 0), end = top + (i == 1 ? tall : ROW);
                Rect b = new Rect(0, Math.max(0, Math.min(VIEW, top)), 1000, Math.max(0, Math.min(VIEW, end)));
                AccessibilityNodeInfo n = rows.get(i).info;
                n.setBoundsInScreen(b);
                n.setVisibleToUser(b.height() > 0);
                n.getExtras().putInt("AccessibilityNodeInfo.unclippedTop", top);
            }
        }

        JSONObject scroll(String args) throws Exception {
            did.clear();
            return a.service.scroll(new JSONObject(args), SystemClock.uptimeMillis() + 45_000);
        }
    }

    /**
     * Wikipedia and many others give their outer frames the height of one screen and let the text run out of them. Below
     * that the page seemed empty in Samsung Internet, and at its end.
     */
    @Test
    public void aPageThatRunsOutOfItsFrameIsReadToItsEnd() throws Exception {
        for (int frames : new int[] {1, 3}) {
            for (boolean cutsBoth : new boolean[] {true, false}) {
                String at = frames + " " + cutsBoth;
                for (int y : new int[] {0, 700, 1150, 1200, 1250, 2500, 4800}) {
                    Page p = new Page(60, frames);
                    p.cutsBoth = cutsBoth;
                    p.standAt(p.known = y);
                    String tree = p.a.service.captureScreen(new JSONObject()).getString("tree");
                    for (int row = (y + ROW - 1) / ROW; row < (y + VIEW) / ROW; row++) {
                        assertTrue(at + " " + y + ": row " + row + " in " + tree, tree.contains("\"Row " + row + "\""));
                    }
                    assertFalse(tree, tree.contains("\"Row " + (y / ROW - 2) + "\""));
                }
                Page p = new Page(60, frames);
                p.cutsBoth = cutsBoth;
                JSONObject r = p.scroll("{\"until_text\":\"Row 55\",\"max_scrolls\":20}");
                assertTrue(at + r, r.getBoolean("found"));
                r = p.scroll("{\"direction\":\"down\",\"max_scrolls\":20}");
                assertTrue(at + r, r.optBoolean("reached_end"));
                assertEquals(at, 4800, p.offset);
                // Not back to the start of the frame in one go.
                p.scroll("{\"direction\":\"up\"}");
                assertTrue(at + " up to " + p.offset, p.offset > 3000 && p.offset < 4800);
                r = p.scroll("{\"until_text\":\"Row 2\",\"exact\":true,\"direction\":\"up\",\"max_scrolls\":20}");
                assertTrue(at + r, r.getBoolean("found"));

                p = new Page(60, frames);
                p.cutsBoth = cutsBoth;
                r = p.a.service.readList(new JSONObject("{\"max_scrolls\":20,\"max_items\":200}"), SystemClock.uptimeMillis() + 45_000);
                assertEquals(at + r, 60, r.getInt("count"));
                assertTrue(at + r, r.getBoolean("reached_end"));
            }
        }
    }

    /** A long page is mostly out of view: that must not be read for frames, which are few and as high as the view. */
    @Test
    public void whatEndsAboveTheViewStaysClosed() throws Exception {
        for (int height : new int[] {ROW, 3 * VIEW}) {
            Node box = node("android.view.View", 0, 0, 1000, 0, "genericContainer");
            box.info.getExtras().putInt("AccessibilityNodeInfo.unclippedTop", -height - 50);
            box.info.getExtras().putInt("AccessibilityNodeInfo.unclippedBottom", -50);
            for (int i = 0; i < 20; i++) {
                Node text = node("android.widget.TextView", 0, 0, 1000, 0, "staticText").text("Old " + i).invisible();
                text.info.getExtras().putInt("AccessibilityNodeInfo.unclippedTop", -height + i * height / 20 - 50);
                text.info.getExtras().putInt("AccessibilityNodeInfo.unclippedBottom", -height + (i + 1) * height / 20 - 50);
                box.add(text);
            }
            box.invisible();
            Node page = node("android.webkit.WebView", 0, 0, 1000, VIEW, "rootWebArea").add(box);
            assertFalse(Visibility.opens(page.info, 0, box.info, Visibility.looks()));
        }
    }

    /** In a chat that stands at its end nearly all is above the view, each answer as high as a frame: looking into them all took seconds. */
    @Test
    public void aFeedAboveTheViewCostsNoTime() throws Exception {
        Page p = new Page(12);
        Node feed = node("android.view.View", 0, 0, 1000, VIEW, "genericContainer");
        feed.info.getExtras().putInt("AccessibilityNodeInfo.unclippedTop", -300 * VIEW);
        for (int i = 0; i < 300; i++) feed.add(above(i - 300, 3));
        feed.add(p.rows.toArray(new Node[0]));
        p.a.clear();
        Node page = node("android.webkit.WebView", 0, 0, 1000, VIEW, "rootWebArea").add(feed);
        p.a.app("Chat", node("android.widget.FrameLayout", 0, 0, 1000, VIEW, null).add(page));
        Live.asked.set(0);
        String tree = p.a.service.captureScreen(new JSONObject()).getString("tree");
        assertTrue(tree, tree.contains("Row 0") && tree.contains("Row 11"));
        assertTrue("asked " + Live.asked, Live.asked.get() < 1000);
    }

    /** The browser says how high a comment is beyond the edges of the page: one higher than the view is still one, a section is not. */
    @Test
    public void aLongCommentStaysInOnePiece() throws Exception {
        for (int texts : new int[] {3, 8}) {
            A11y a = new A11y();
            Node page = node("android.webkit.WebView", 0, 0, 1000, VIEW, "rootWebArea").scroll();
            int[] edges = {-400, 100, 2 * VIEW, 2 * VIEW + 300};
            for (int i = 0; i < 3; i++) {
                Node comment = part(edges[i], edges[i + 1], "genericContainer");
                int high = (edges[i + 1] - edges[i]) / texts;
                for (int k = 0; k < texts; k++) {
                    comment.add(part(edges[i] + k * high, edges[i] + (k + 1) * high, "staticText").text("Fan " + i + " part " + k));
                }
                page.add(comment);
            }
            a.app("Forum", node("android.widget.FrameLayout", 0, 0, 1000, VIEW, null).add(page));
            JSONObject r = a.service.readList(new JSONObject("{\"max_scrolls\":0}"), SystemClock.uptimeMillis() + 45_000);
            String all = r.getJSONArray("items").toString();
            assertEquals(texts + ": " + r, texts == 3, r.getInt("count") == 2);
            assertTrue(all, all.contains("Fan 1 part 0") && all.contains("Fan 0 part " + (texts - 1)));
        }
        // An article is not cut at what one row can say because its wrapper takes clicks.
        A11y a = new A11y();
        Node main = part(100, 6 * VIEW, "main").click();
        for (int k = 0; k < 24; k++) main.add(part(100 + k * 280, 100 + (k + 1) * 280, "staticText").text("Paragraph " + k));
        Node page = node("android.webkit.WebView", 0, 0, 1000, VIEW, "rootWebArea").scroll().add(part(0, 100, "staticText").text("News"), main);
        a.app("Paper", node("android.widget.FrameLayout", 0, 0, 1000, VIEW, null).add(page));
        JSONObject r = a.service.readList(new JSONObject("{\"max_scrolls\":0}"), SystemClock.uptimeMillis() + 45_000);
        assertEquals(r.toString(), 5, r.getInt("count"));
    }

    /** A part of a page from top to end, which the browser cuts off at the edges of the view. */
    private static Node part(int top, int end, String role) {
        Node n = node(role.equals("staticText") ? "android.widget.TextView" : "android.view.View",
                0, Math.max(0, Math.min(VIEW, top)), 1000, Math.max(0, Math.min(VIEW, end)), role);
        n.info.getExtras().putInt("AccessibilityNodeInfo.unclippedTop", top);
        n.info.getExtras().putInt("AccessibilityNodeInfo.unclippedBottom", end);
        return end <= 0 || top >= VIEW ? n.invisible() : n;
    }

    /** One of its answers, with parts in parts. */
    private static Node above(int at, int depth) {
        Node n = node("android.view.View", 0, 0, 1000, 0, "genericContainer");
        n.info.getExtras().putInt("AccessibilityNodeInfo.unclippedTop", at * VIEW);
        n.info.getExtras().putInt("AccessibilityNodeInfo.unclippedBottom", (at + 1) * VIEW - 10);
        for (int i = 0; depth > 0 && i < 4; i++) n.add(above(at, depth - 1));
        return n.invisible();
    }

    /** One scroll goes over most of the view and leaves a part of it to be seen again. */
    @Test
    public void onePhoneScrollIsMostOfTheView() throws Exception {
        for (boolean late : new boolean[] {false, true}) {
            for (String more : new String[] {"", ",\"return_tree\":false"}) {
                Page p = new Page(60);
                p.late = late;
                JSONObject r = p.scroll("{\"direction\":\"down\"" + more + "}");
                assertEquals(late + more, Arrays.asList("scroll down", "page down"), p.did);
                assertEquals(late + more, 720, p.offset);
                assertEquals(1, r.getInt("scrolls"));
                assertEquals("accessibility_scroll", r.getString("method"));
                assertFalse(r.toString(), r.has("reached_end") || r.has("moved"));
                // At once: it waits until the browser knows where the first one ended.
                p.scroll("{\"direction\":\"up\"" + more + "}");
                assertEquals(late + more, Arrays.asList("scroll up", "page up"), p.did);
                assertEquals(0, p.offset);
            }
        }
    }

    /** Until the browser has read the page again its edge is not where it says: no row is read before. */
    @Test
    public void nothingIsReadBeforeTheBrowserKnowsWhereThePageIs() throws Exception {
        Page p = new Page(60);
        p.late = true;
        p.lateBy = 600;
        for (String args : new String[] {"{}", "{\"settle\":\"fast\"}", "{\"until_text\":\"Row 30\",\"settle\":\"none\"}"}) {
            p.scroll(args);
            assertEquals(args, p.offset, p.known);
        }
        assertTrue("on to row 30: " + p.offset, p.offset > 1440);
    }

    /** What scrolls in the other half says nothing about this page: no scroll starts, and no row is read, too early. */
    @Test
    public void anotherWindowThatScrollsIsNotTheBrowsersWord() throws Exception {
        new Page(60).scroll("{}"); // the first one is slow, and the clock of the test runs on
        try {
            for (int lateBy : new int[] {200, 600}) {
                for (String args : new String[] {"{}", "{\"settle\":\"fast\"}"}) {
                    Page p = new Page(60);
                    p.late = true;
                    p.lateBy = lateBy;
                    beside = p.a;
                    p.scroll(args);
                    assertEquals(lateBy + args + p.did, 720, p.offset);
                    assertEquals(lateBy + args, p.offset, p.known);
                }
            }
        } finally {
            beside = null;
        }
    }

    /**
     * With another app beside it that has the focus an action waits until that has moved. What the browser says of the
     * scroll meanwhile counts, or with two assistants side by side each scroll would wait for it to the limit.
     */
    @Test
    public void theBrowsersWordCountsAlsoWhileTheFocusMoves() throws Exception {
        for (String args : new String[] {"{}", "{\"settle\":\"fast\"}"}) {
            Page p = new Page(60);
            Node notes = node("android.widget.FrameLayout", 1020, 0, 2000, VIEW, null);
            AccessibilityWindowInfo own = p.a.service.getWindows().get(0),
                    other = p.a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Notes", new Rect(1020, 0, 2000, VIEW), notes);
            shadowOf(own).setFocused(false);
            shadowOf(other).setFocused(true);
            p.late = true;
            p.lateBy = 20;
            p.scroll(args); // the first one is slow, and the clock of the test runs on
            List<Long> at = new ArrayList<>();
            p.then = () -> at.add(SystemClock.uptimeMillis());
            p.scroll(args);
            assertEquals(args + p.did, 1440, p.offset);
            assertEquals(args, 2, at.size());
            assertTrue(args + " " + (at.get(1) - at.get(0)) + " ms to the second one", at.get(1) - at.get(0) < WebScroll.MOVE_MS);
        }
    }

    /** In a text higher than the view every screen looks the same: the page moved all the same, and is not sent to the text's end. */
    @Test
    public void aTextHigherThanTheViewIsNotJumpedOver() throws Exception {
        Page p = new Page(20);
        p.tall = 6000;
        p.standAt(0);
        for (int i = 1; i <= 6; i++) {
            JSONObject r = p.scroll("{}");
            assertEquals(p.did.toString(), 720 * i, p.offset);
            assertEquals(1, r.getInt("scrolls"));
            assertFalse(r.toString(), r.has("moved") || r.has("reached_end"));
        }
    }

    /** Where two scrolls would leave nothing to be seen again there is one, the one that goes further. */
    @Test
    @Config(qualifiers = "hdpi")
    public void oneLongerScrollWhereTwoAreTooMuch() throws Exception {
        Page p = new Page(60);
        p.scroll("{}");
        assertEquals(Arrays.asList("page down"), p.did);
        assertEquals(800, p.offset);
    }

    /** At the end of the page, after a pause and in a list of the page there is no second one. */
    @Test
    public void aPageThatEndsIsNotPushedOn() throws Exception {
        Page p = new Page(14); // 200 to go
        p.scroll("{}");
        assertEquals(Arrays.asList("scroll down"), p.did);
        assertEquals(200, p.offset);

        p = new Page(16); // 400 to go: the second one brings it to its end
        p.scroll("{}");
        assertEquals(2, p.did.size());
        assertEquals(400, p.offset);

        Page paused = new Page(60);
        paused.then = () -> TestApp.prefs().edit().putBoolean(Prefs.KEY_PAUSED, true).commit();
        JSONObject r = paused.scroll("{\"return_tree\":false}");
        assertEquals("nothing goes out after a pause", Arrays.asList("scroll down"), paused.did);
        assertEquals("sent", r.getString("outcome"));
        TestApp.prefs().edit().putBoolean(Prefs.KEY_PAUSED, false).commit();

        Page locked = new Page(60);
        android.app.KeyguardManager lock = RuntimeEnvironment.getApplication().getSystemService(android.app.KeyguardManager.class);
        locked.then = () -> shadowOf(lock).setKeyguardLocked(true);
        try {
            locked.scroll("{\"return_tree\":false}");
        } finally {
            shadowOf(lock).setKeyguardLocked(false);
        }
        assertEquals("nor once the phone is locked", Arrays.asList("scroll down"), locked.did);

        Page list = new Page(60);
        list.page.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "list");
        list.scroll("{}");
        assertEquals("a list in a page goes far enough", 1, list.did.size());
    }

    /** Links for a keyboard above the page seem to be left there, but the browser says that the page stands at its top. */
    @Test
    public void linksKeptAboveThePageAreNotMoreOfIt() throws Exception {
        for (String more : new String[] {"", ",\"until_text\":\"Nowhere\""}) {
            Page p = new Page(30);
            p.named = true;
            List<AccessibilityNodeInfo> kids = ReflectionHelpers.getField(shadowOf(p.page.info), "children");
            for (int i = 0; i < 3; i++) {
                Node skip = node("android.widget.TextView", 0, 0, 1000, 0, "link").text("Skip " + i).invisible();
                skip.info.getExtras().putInt("AccessibilityNodeInfo.unclippedTop", -90 + 20 * i);
                skip.info.getExtras().putInt("AccessibilityNodeInfo.unclippedBottom", -70 + 20 * i);
                kids.add(i, skip.info);
            }
            JSONObject r = p.scroll("{\"direction\":\"down\",\"max_scrolls\":2}");
            assertFalse(r.toString(), r.has("moved") || r.has("reached_end"));
            r = p.scroll("{\"direction\":\"up\",\"max_scrolls\":9" + more + "}");
            assertEquals(0, p.offset);
            assertTrue(r.toString(), r.optBoolean("reached_end"));
            assertFalse(r.toString(), r.has("moved") || r.has("max_scrolls_reached"));
        }
        // Another page in the same window, far from its start, that a dialog holds still.
        Page p = new Page(60);
        p.named = true;
        p.scroll("{\"direction\":\"down\",\"max_scrolls\":1}");
        p.scroll("{\"direction\":\"up\",\"max_scrolls\":3}");
        assertEquals(0, p.offset);
        p.standAt(4000);
        for (int i = 0; i < 4; i++) p.rows.get(i).info.getExtras().putInt("AccessibilityNodeInfo.unclippedBottom", (i + 1) * ROW - 4000);
        shadowOf(p.page.info).setOnPerformActionListener((action, args) -> true);
        JSONObject r = p.scroll("{\"direction\":\"up\",\"max_scrolls\":3}");
        assertFalse(r.toString(), r.has("reached_end"));
        assertFalse(r.toString(), r.optBoolean("moved", true));
    }

    /** The time of a call can be up just when the page has come to its top and did not move once more. */
    @Test
    public void theTopIsToldAlsoWhenTheTimeIsUp() throws Exception {
        for (int ms = 2500; ms <= 7000; ms += 500) {
            Page p = new Page(30);
            p.named = true;
            List<AccessibilityNodeInfo> kids = ReflectionHelpers.getField(shadowOf(p.page.info), "children");
            for (int i = 0; i < 3; i++) {
                Node skip = node("android.widget.TextView", 0, 0, 1000, 0, "link").text("Skip " + i).invisible();
                skip.info.getExtras().putInt("AccessibilityNodeInfo.unclippedTop", -90 + 20 * i);
                skip.info.getExtras().putInt("AccessibilityNodeInfo.unclippedBottom", -70 + 20 * i);
                kids.add(i, skip.info);
            }
            p.scroll("{\"direction\":\"down\",\"max_scrolls\":2}");
            JSONObject r = p.a.service.scroll(new JSONObject("{\"direction\":\"up\",\"max_scrolls\":9}"), SystemClock.uptimeMillis() + ms);
            assertFalse(ms + " " + r, r.has("moved"));
            assertFalse(ms + " " + r, r.optBoolean("reached_end") && (p.offset > 0 || r.has("budget_exhausted")));
        }
    }

    /** A table in the page moves on its own: that there is more of it is told, and what to read it with. */
    @Test
    public void aListInThePageThatHoldsMoreIsNamed() throws Exception {
        for (String what : new String[] {"more", "named", "plain", "name taken", "nameless", "midway", "midway in view", "all shown", "sideways", "small"}) {
            Page p = new Page(30);
            Node part = part(p, 1, 400, "part");
            int right = what.equals("small") ? 300 : 1000;
            // Any other box of the page comes before one that is a plain box.
            boolean plain = what.equals("plain") || what.startsWith("name");
            Node table = node(plain && !what.equals("named") ? "android.view.View" : "android.widget.GridView", 0, 100, right, 400, "grid").scroll();
            if (what.equals("named")) table.id("stock");
            if (what.equals("name taken")) p.rows.get(0).text("Name 0");
            if (what.equals("nameless")) p.rows.get(0).add(node("android.widget.TextView", 0, 0, 300, 50, "staticText").text("Name 0"),
                    node("android.widget.TextView", 300, 0, 600, 50, "staticText").text("Name 1"),
                    node("android.widget.TextView", 600, 0, 900, 50, "staticText").text("Name 2"));
            table.info.addAction(what.equals("sideways") ? AccessibilityAction.ACTION_SCROLL_RIGHT : AccessibilityAction.ACTION_SCROLL_DOWN);
            // At its end, with nothing below.
            boolean midway = what.startsWith("midway"), kept = what.equals("midway in view");
            int from = midway ? -37 : 0;
            for (int i = 0; i < 40; i++) {
                int top = 100 + (i + from) * 100;
                // Chromium calls visible what the list hides within the view of the page, where it would be.
                boolean over = kept && top == 0;
                Node row = node("android.view.View", 0, over ? 0 : edge(top), right, over ? 100 : edge(top + 100), "row");
                row.info.getExtras().putInt("AccessibilityNodeInfo.unclippedTop", top);
                row.info.getExtras().putInt("AccessibilityNodeInfo.unclippedBottom", top + 100);
                Node name = node("android.widget.TextView", 0, over ? 0 : edge(top), right, over ? 100 : edge(top + 100), "staticText").text("Name " + (i + from));
                if (over) {
                    row.info.getExtras().putBoolean("AccessibilityNodeInfo.offscreen", true);
                    name.info.getExtras().putBoolean("AccessibilityNodeInfo.offscreen", true);
                } else if (top < 100) {
                    row.invisible();
                    name.invisible();
                }
                if (top >= 400) {
                    if (what.equals("all shown")) break;
                    row.invisible();
                    name.invisible();
                }
                table.add(row.add(name));
            }
            part.add(table);
            p.standAt(0);
            JSONObject r = p.a.service.readList(new JSONObject("{\"max_scrolls\":30}"), SystemClock.uptimeMillis() + 45_000);
            assertTrue(what + r, r.getBoolean("reached_end"));
            assertTrue(what + r, r.getString("items").contains("Name 2"));
            boolean told = plain || what.equals("more") || midway;
            assertEquals(what + r, told, r.has("inner_lists"));
            if (!told) continue;
            JSONObject list = r.getJSONArray("inner_lists").getJSONObject(0);
            assertEquals(what + r, "Name 0", list.getString("text"));
            assertEquals(what + r, what.equals("named") ? "stock" : "", list.optString("res_id"));
            assertEquals(what + r, midway, list.optBoolean("starts_midway"));
            assertEquals(what + r, midway, r.getString("hint").contains("direction up"));
            String within = what.equals("named") ? "{\"res_id\":\"stock\"}" : what.equals("plain") ? "{\"text\":\"Name 0\"}"
                    : what.equals("name taken") ? "{\"text\":\"Name 1\"}" : what.equals("nameless") ? "" : "{\"class\":\"GridView\"}";
            assertEquals(what + r, within, list.optString("within"));
            assertTrue(what + r, r.getString("hint").contains(within.isEmpty() ? "stands only in this list" : "here " + within + "."));
            if (within.isEmpty()) continue;
            // What is named there reads that list, and leaves the page where it is.
            p.standAt(0);
            p.did.clear();
            // Another table is in view again by then, one that does not scroll.
            if (what.equals("more")) {
                List<AccessibilityNodeInfo> all = ReflectionHelpers.getField(shadowOf(p.page.info), "children");
                all.add(0, node("android.widget.GridView", 0, 0, 1000, 100, "table").add(node("android.widget.TextView", 0, 0, 1000, 100, "staticText").text("Prices")).info);
            }
            r = p.a.service.readList(new JSONObject().put("max_scrolls", 2).put("within", new JSONObject(within)), SystemClock.uptimeMillis() + 45_000);
            assertEquals(what + r, (kept ? "Name -1," : "") + "Name 0,Name 1,Name 2", texts(r));
            assertEquals(what + p.did, "[]", p.did.toString());
        }
    }

    private static int edge(int y) {
        return Math.max(100, Math.min(400, y));
    }

    private static String texts(JSONObject r) throws Exception {
        StringBuilder all = new StringBuilder();
        for (int i = 0; i < r.getJSONArray("items").length(); i++) {
            all.append(i == 0 ? "" : ",").append(r.getJSONArray("items").getJSONObject(i).getString("text"));
        }
        return all.toString();
    }

    /** Samsung Internet draws a page and tells of it only when it is loaded to its end. */
    @Test
    public void aPageThatIsDrawnIsReadOnceTheBrowserTellsOfIt() throws Exception {
        android.content.IntentFilter pages = new android.content.IntentFilter(android.content.Intent.ACTION_MAIN);
        pages.addCategory(android.content.Intent.CATEGORY_APP_BROWSER);
        android.content.ComponentName browser = new android.content.ComponentName(APP, APP + ".Main");
        shadowOf(TestApp.app().getPackageManager()).addActivityIfNotPresent(browser);
        shadowOf(TestApp.app().getPackageManager()).addIntentFilterForActivity(browser, pages);
        for (String what : new String[] {"late", "never", "elsewhere", "empty tab", "own screen", "drawn by itself"}) {
            int ms = what.equals("late") ? 6000 : -1;
            Page p = new Page(30);
            List<AccessibilityNodeInfo> shown = ReflectionHelpers.getField(shadowOf(p.root.info), "children");
            AccessibilityNodeInfo page = shown.get(0);
            shown.clear();
            p.root.add(node("android.view.SurfaceView", 0, 0, 1000, VIEW, null), node("android.widget.Button", 0, 0, 100, 60, null).text("Reload").click());
            if (what.equals("empty tab")) p.root.add(node("android.widget.EditText", 100, 0, 900, 60, null).edit().text("about:blank"));
            if (what.equals("own screen")) p.root.add(node("android.widget.TextView", 100, VIEW / 2 - 40, 900, VIEW / 2 + 40, null).text("No downloads"));
            if (what.equals("drawn by itself")) p.root.add(node("android.webkit.WebView", 0, 60, 1000, VIEW, "rootWebArea"));
            // The page went on to an app, or somebody opened one.
            if (what.equals("elsewhere")) sayLater(() -> p.a.clear().app("Chat", Node.of("com.example.chat", "android.widget.FrameLayout", 0, 0, 1000, VIEW)
                    .add(Node.of("com.example.chat", "android.widget.ListView", 0, 0, 1000, VIEW).add(
                            Node.of("com.example.chat", "android.widget.TextView", 0, 0, 1000, 100).text("A secret"),
                            Node.of("com.example.chat", "android.widget.TextView", 0, 100, 1000, 200).text("Another")))), 3000);
            if (ms > 0) sayLater(() -> {
                shown.clear();
                shown.add(page);
            }, ms);
            long start = SystemClock.uptimeMillis();
            JSONObject r;
            try {
                r = p.a.service.readList(new JSONObject("{\"max_scrolls\":30}"), start + 45_000);
            } catch (BridgeException e) {
                r = e.toJson(true);
            }
            long took = SystemClock.uptimeMillis() - start;
            if (ms > 0) {
                assertEquals(r.toString(), 30, r.optInt("count"));
                continue;
            }
            if (what.equals("elsewhere")) {
                assertEquals(r.toString(), "app_changed", r.optString("stopped_by"));
                assertFalse(r.toString(), r.toString().contains("secret"));
                assertTrue("after " + took, took < 8000);
                continue;
            }
            assertEquals(what + r, "no_list", r.optString("error_code"));
            if (!what.equals("never")) {
                assertTrue(what + " after " + took, took < 5000);
                assertFalse(what + r, r.toString().contains("handed over"));
                assertEquals(what + r, what.equals("drawn by itself"), r.optString("hint").startsWith("The web page has nothing to read so far"));
                continue;
            }
            assertTrue(r.toString(), r.getString("error").contains("not in the tree yet") && r.getString("hint").contains("phone_wait"));
            assertTrue("after " + took, took > 10_000 && took < 25_000);
            // Nor is a text that is not there called missing without a word about that.
            PhoneAccessibilityService.instance = p.a.service;
            RpcDispatcher rpc = new RpcDispatcher(p.a.service);
            r = rpc.dispatch("click", new JSONObject("{\"text\":\"Row 3\"}"), SystemClock.uptimeMillis() + 8000, "test", 0);
            assertEquals(r.toString(), "no_match", r.optString("error_code"));
            assertTrue(r.toString(), r.optString("hint").startsWith("The browser has not handed over"));
        }
    }

    /** What a page keeps off the screen, near its end or far from its start, does not make it go on. */
    @Test
    public void whatIsKeptOffThePageIsNotMoreOfIt() throws Exception {
        for (boolean up : new boolean[] {false, true}) {
            for (boolean list : new boolean[] {false, true}) {
                Page p = new Page(30);
                p.named = true;
                List<AccessibilityNodeInfo> kids = ReflectionHelpers.getField(shadowOf(p.page.info), "children");
                Node off = node("android.view.View", 0, up ? 0 : VIEW, 1000, up ? 0 : VIEW, "genericContainer").invisible();
                for (int i = 0; i < (up ? 2 : 5); i++) {
                    Node link = node("android.widget.TextView", 0, up ? 0 : VIEW, 1000, up ? 0 : VIEW, "link").text((up ? "Skip " : "Share ") + i).invisible();
                    link.info.getExtras().putInt("AccessibilityNodeInfo.unclippedTop", up ? -9999 : VIEW + 60 + 100 * i);
                    link.info.getExtras().putInt("AccessibilityNodeInfo.unclippedBottom", up ? -9939 : VIEW + 140 + 100 * i);
                    off.add(link);
                }
                off.info.getExtras().putInt("AccessibilityNodeInfo.unclippedTop", up ? 0 : VIEW + 40);
                off.info.getExtras().putInt("AccessibilityNodeInfo.unclippedBottom", up ? 0 : VIEW + 600);
                kids.add(up ? 0 : kids.size(), off.info);
                String dir = up ? "up" : "down";
                p.scroll("{\"direction\":\"down\",\"max_scrolls\":2}");
                JSONObject r = list ? p.a.service.readList(new JSONObject("{\"max_scrolls\":30,\"direction\":\"" + dir + "\"}"), SystemClock.uptimeMillis() + 45_000)
                        : p.scroll("{\"direction\":\"" + dir + "\",\"max_scrolls\":15}");
                assertEquals(dir + r, up ? 0 : 30 * ROW - VIEW, p.offset);
                assertTrue(dir + r, r.optBoolean("reached_end"));
                assertFalse(dir + r, r.has("moved") || r.optString("stopped_by").equals("no_progress"));
            }
        }
        // The page got more rows since, and a dialog holds it still. Or it is another one, far from its start.
        for (int frames : new int[] {0, 3}) {
            for (boolean up : new boolean[] {false, true}) {
                Page p = new Page(90, frames);
                p.named = true;
                int all = p.rows.size();
                List<Node> later = new ArrayList<>(p.rows.subList(30, all));
                p.rows.subList(30, all).clear();
                p.scroll("{\"direction\":\"down\",\"max_scrolls\":15}");
                assertEquals(30 * ROW - VIEW, p.offset);
                if (up) p.scroll("{\"direction\":\"up\",\"max_scrolls\":15}");
                p.rows.addAll(later);
                p.standAt(up ? 4000 : p.offset);
                for (int i = 0; i < all; i++) p.rows.get(i).info.getExtras().putInt("AccessibilityNodeInfo.unclippedBottom", (i + 1) * ROW - p.offset);
                shadowOf(p.page.info).setOnPerformActionListener((action, args) -> true);
                JSONObject r = p.scroll("{\"direction\":\"" + (up ? "up" : "down") + "\",\"max_scrolls\":3}");
                assertFalse(frames + " " + up + r, r.has("reached_end"));
            }
        }
        // A closed menu above the page, higher than the view.
        Page p = new Page(30);
        p.named = true;
        Node menu = node("android.view.View", 0, 0, 1000, 0, "genericContainer").invisible();
        for (int i = 0; i < 5; i++) {
            Node link = node("android.widget.TextView", 0, 0, 1000, 0, "link").text("Menu " + i).invisible();
            link.info.getExtras().putInt("AccessibilityNodeInfo.unclippedTop", -1400 + 200 * i);
            link.info.getExtras().putInt("AccessibilityNodeInfo.unclippedBottom", -1300 + 200 * i);
            menu.add(link);
        }
        menu.info.getExtras().putInt("AccessibilityNodeInfo.unclippedTop", -1400);
        menu.info.getExtras().putInt("AccessibilityNodeInfo.unclippedBottom", 0);
        ReflectionHelpers.<List<AccessibilityNodeInfo>>getField(shadowOf(p.page.info), "children").add(0, menu.info);
        p.scroll("{\"direction\":\"down\",\"max_scrolls\":2}");
        JSONObject r = p.scroll("{\"direction\":\"up\",\"max_scrolls\":9}");
        assertTrue(r.toString(), r.optBoolean("reached_end"));
    }

    private static Node part(Page p, int row, int tall, String id) {
        p.tall = tall;
        Node part = p.rows.get(row);
        part.info.setText(null);
        part.info.setClassName("android.view.View");
        part.id(id);
        Live.rows.put(part.info.getViewIdResourceName(), part);
        return part;
    }

    /** What counts as a part without its text: not a layer over words, nor a place that got a picture, but boxes in a box do. */
    @Test
    public void whatHasNothingToRead() throws Exception {
        for (String what : new String[] {"empty boxes", "layer", "named link", "picture", "scraps", "partly above", "in time"}) {
            Page p = new Page(40);
            Node part = part(p, 1, what.equals("partly above") || what.equals("in time") ? 1300 : 600, "part");
            if (what.equals("empty boxes")) {
                part.add(node("android.view.View", 0, 100, 1000, 400, "paragraph"), node("android.view.View", 0, 400, 1000, 700, "paragraph"));
            } else if (what.equals("layer")) {
                part.add(node("android.view.View", 0, 100, 1000, 700, "genericContainer"),
                        node("android.widget.TextView", 20, 600, 900, 680, "staticText").text("Headline"));
            } else if (what.equals("named link")) {
                part.click().text("Shoes").add(node("android.view.View", 0, 100, 1000, 700, "genericContainer"));
            } else if (what.equals("scraps")) {
                part.add(node("android.widget.TextView", 0, 100, 60, 150, "staticText").text("The"),
                        node("android.widget.TextView", 60, 100, 300, 150, "staticText").text("Accept"),
                        node("android.widget.TextView", 300, 100, 900, 150, "staticText").text("header tells what a client takes"),
                        node("android.widget.TextView", 900, 100, 910, 150, "staticText").text("."),
                        node("android.view.View", 0, 160, 1000, 700, "genericContainer"));
            }
            p.standAt(0);
            int[] steps = {0};
            p.then = () -> {
                if (++steps[0] != 1) return;
                List<AccessibilityNodeInfo> in = ReflectionHelpers.getField(shadowOf(part.info), "children");
                for (AccessibilityNodeInfo k : in == null ? new ArrayList<AccessibilityNodeInfo>() : in) {
                    k.setBoundsInScreen(new Rect(0, 0, 1000, 0));
                    k.setVisibleToUser(false);
                }
                if (what.equals("picture")) part.add(node("android.widget.Image", 0, 0, 1000, 0, "image").invisible());
                if (what.equals("in time")) part.add(node("android.widget.TextView", 0, 0, 1000, 300, "staticText").text("All of it"));
                if (what.equals("partly above")) part.add(node("android.widget.TextView", 0, 0, 1000, 0, "staticText").text("Early").invisible(),
                        node("android.widget.TextView", 0, 100, 1000, 300, "staticText").text("Late"));
            };
            JSONObject r = p.a.service.readList(new JSONObject("{\"max_scrolls\":30}"), SystemClock.uptimeMillis() + 45_000);
            boolean told = what.equals("empty boxes") || what.equals("scraps") || what.equals("partly above");
            assertEquals(what + r.opt("unread_after") + r, told ? 1 : 0, r.optInt("unread_parts"));
            if (told) assertEquals(what + r, what.equals("scraps") ? "[\"header tells what a client takes\"]" : "[\"Row 0\"]", r.optString("unread_after"));
            assertEquals(what + r, what.equals("partly above"), r.optString("hint").contains("got their text only after"));
        }
    }

    /** On the way up the text before a part comes with the next screen; nothing comes before what a page begins with. */
    @Test
    public void whatComesBeforeAnUnreadPart() throws Exception {
        for (boolean up : new boolean[] {true, false}) {
            Page p = new Page(40);
            if (!up) part(p, 0, 600, "first");
            part(p, 1, 600, "part");
            p.standAt(p.known = up ? 3000 : 0);
            JSONObject r = p.a.service.readList(new JSONObject("{\"max_scrolls\":30,\"direction\":\"" + (up ? "up" : "down") + "\"}"),
                    SystemClock.uptimeMillis() + 45_000);
            assertEquals(r.toString(), 1, r.optInt("unread_parts"));
            assertEquals(r.toString(), up ? "[\"Row 0\"]" : "[\"\"]", r.optString("unread_after"));
            assertEquals(r.toString(), !up, r.getString("hint").contains("comes before every text"));
        }
    }

    /** A paragraph that the browser gives without its text is missed in the answer, unless the text comes while the list is read. */
    @Test
    public void aPartOfThePageWithoutItsTextIsTold() throws Exception {
        for (boolean comes : new boolean[] {false, true}) {
            Page p = new Page(40);
            p.tall = 400;
            Node part = p.rows.get(1);
            part.info.setText(null);
            part.info.setClassName("android.view.View");
            part.id("part");
            Live.rows.put(part.info.getViewIdResourceName(), part);
            p.standAt(0);
            if (comes) p.then = () -> part.text("Row 1");
            JSONObject r = p.a.service.readList(new JSONObject("{\"max_scrolls\":30}"), SystemClock.uptimeMillis() + 45_000);
            assertTrue(r.toString(), r.getBoolean("reached_end"));
            assertEquals(r.toString(), 1, r.optInt("unread_parts"));
            assertEquals(r.toString(), "[\"Row 0\"]", r.optString("unread_after"));
            assertEquals(r.toString(), !comes, r.optString("hint").contains("reload the page"));
            // It came above the view, where no later look at the page finds it.
            assertFalse(r.toString(), r.getString("items").contains("\"Row 1\""));
            assertEquals(r.toString(), comes, r.optString("hint").contains("read on from there"));
        }
        // What gets its text while it is in view is read, and is no gap.
        Page p = new Page(40);
        p.tall = 1000;
        Node part = p.rows.get(1);
        part.info.setText(null);
        part.info.setClassName("android.view.View");
        part.id("part");
        Live.rows.put(part.info.getViewIdResourceName(), part);
        p.standAt(0);
        p.then = () -> part.text("Row 1");
        JSONObject r = p.a.service.readList(new JSONObject("{\"max_scrolls\":30}"), SystemClock.uptimeMillis() + 45_000);
        assertTrue(r.toString(), r.getString("items").contains("\"Row 1\""));
        assertFalse(r.toString(), r.has("unread_parts"));
        // A heading with nothing below it reads as a row.
        p = new Page(40);
        p.tall = 500;
        Node section = p.rows.get(1);
        section.info.setText(null);
        section.info.setClassName("android.view.View");
        section.id("section");
        Live.rows.put(section.info.getViewIdResourceName(), section);
        section.add(node("android.widget.TextView", 0, 100, 1000, 160, "heading").text("Usage"), node("android.view.View", 0, 160, 1000, 600, "genericContainer"));
        p.standAt(0);
        r = p.a.service.readList(new JSONObject("{\"max_scrolls\":30}"), SystemClock.uptimeMillis() + 45_000);
        assertEquals(r.toString(), 1, r.optInt("unread_parts"));
        assertEquals(r.toString(), "[\"Usage\"]", r.optString("unread_after"));
    }

    /** Every row is on one of the screens that were read. */
    @Test
    public void nothingOfThePageIsPassedUnread() throws Exception {
        Page p = new Page(60);
        JSONObject r = p.a.service.readList(new JSONObject("{\"max_scrolls\":30}"), SystemClock.uptimeMillis() + 45_000);
        assertEquals(r.toString(), 60, r.getInt("count"));
        assertTrue(r.getBoolean("reached_end"));
        assertTrue("so many scrolls: " + r.getInt("scrolls"), r.getInt("scrolls") <= 9);
    }

    /** The title is on the node of the page, not on the page: it is not scrolled to, and a click on it hits nothing. */
    @Test
    public void theTitleOfThePageIsNoTextOnIt() throws Exception {
        Page p = new Page(20);
        JSONObject r = p.scroll("{\"until_text\":\"Orders\"}");
        assertFalse(r.toString(), r.getBoolean("found"));
        assertTrue(r.toString(), r.getBoolean("reached_end"));
        for (String args : new String[] {"{\"text\":\"Orders\"}", "{\"text_regex\":\"^Ord\"}", "{\"text\":\"Orders\",\"class\":\"Button\"}"}) {
            try {
                fail(args + p.a.service.click(new JSONObject(args)));
            } catch (BridgeException e) {
                assertEquals(args, "no_match", e.code);
                String said = e.toJson(true).toString();
                assertFalse(said, said.contains("leave out class"));
                assertEquals(said, !args.contains("class"), said.contains("title of the page"));
            }
        }
        // It is still there to be looked for, and in the tree.
        assertTrue(p.a.capture("{}").contains("WebView \"Orders\""));
        assertTrue(p.a.service.waitFor(new JSONObject("{\"text\":\"Orders\",\"timeout_ms\":500}"), SystemClock.uptimeMillis() + 9000).getBoolean("matched"));

        // Where the page says it as well, that is what is meant.
        p.rows.get(3).text("Orders (3)");
        r = p.scroll("{\"until_text\":\"Orders\",\"direction\":\"up\"}");
        assertTrue(r.toString(), r.getBoolean("found"));
        assertEquals("Orders (3)", r.getJSONObject("match").getString("text"));
    }

    /** The way of until_text was the wrong one: the page still has the row on the other side, and the answer says so. */
    @Test
    public void aTextThatLiesTheOtherWayIsNotJustMissing() throws Exception {
        for (String tree : new String[] {"", ",\"return_tree\":false"}) {
            Page p = new Page(30);
            // Another list on the screen has something like it, too.
            Node other = node("android.widget.TextView", 1000, 900, 1080, 900, null).text("Row 77 of the other list").invisible();
            Node list = node("android.widget.ListView", 1000, 0, 1080, 900, null).scroll().add(other);
            list.info.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD);
            p.root.add(list).into(p.a.service.getWindows().get(0));
            p.standAt(400);
            p.known = 400;
            JSONObject r = p.scroll("{\"direction\":\"up\",\"until_text\":\"Row 25\"" + tree + "}");
            assertEquals(r.toString(), "sent", r.getString("outcome"));
            assertTrue(r.toString(), r.getBoolean("reached_end") && !r.getBoolean("found"));
            assertTrue(r.toString(), r.getString("hint").startsWith("It is further down, off the screen"));
            assertEquals("it does not turn round by itself", 0, p.offset);

            for (int id : new int[] {android.R.id.accessibilityActionScrollUp, android.R.id.accessibilityActionPageUp}) {
                p.page.info.removeAction(new AccessibilityAction(id, null));
            }
            for (String[] c : new String[][] {{"Row 25", "end. It is further down, off the screen"}, {"Row 77", " end."}}) {
                try {
                    fail("" + p.scroll("{\"direction\":\"up\",\"until_text\":\"" + c[0] + "\"" + tree + "}"));
                } catch (BridgeException e) {
                    assertEquals("reached_end not_sent", e.code + " " + e.outcome);
                    assertTrue(e.getMessage(), c[1].equals(" end.") ? e.getMessage().endsWith(c[1]) : e.getMessage().contains(c[1]));
                }
            }
            p.standAt(1800);
            p.known = 1800;
            r = p.scroll("{\"direction\":\"down\",\"until_text\":\"Row 77\"" + tree + "}");
            assertTrue(r.toString(), r.getBoolean("reached_end") && !r.getBoolean("found"));
            assertFalse("of the other list nothing is said: " + r, r.optString("hint").contains("further"));
        }
    }

    /** The short answer says as well that a page under a dialog stayed where it was, and that one that fits the screen has no more. */
    @Test
    public void theShortAnswerSaysThatAPageIsLocked() throws Exception {
        for (boolean locked : new boolean[] {true, false}) {
            Page p = new Page(locked ? 60 : 12);
            p.page.info.setScrollable(false);
            for (AccessibilityAction a : new ArrayList<>(p.page.info.getActionList())) p.page.info.removeAction(a);
            swipesArrive(p.a);
            JSONObject r = p.scroll("{\"return_tree\":false}");
            assertEquals(r.toString(), locked, r.has("moved") && !r.getBoolean("moved"));
            assertEquals(r.toString(), !locked, r.optBoolean("reached_end"));
            assertFalse(r.toString(), r.has("screen"));
            assertEquals("gesture_swipe", r.getString("method"));
        }
    }

    private static void swipesArrive(A11y a) {
        ReflectionHelpers.setField(shadowOf(a.service), "gesturesDispatched", new ArrayList<ShadowAccessibilityService.GestureDispatch>() {
            @Override
            public boolean add(ShadowAccessibilityService.GestureDispatch d) {
                d.callback().onCompleted(d.description());
                return super.add(d);
            }
        });
    }

    /** With the keyboard open half of a short page is out of sight, and only its box with some lines of text says that it scrolls. */
    @Test
    public void aBoxToWriteInIsNotThePage() throws Exception {
        for (String dir : new String[] {"up", "down"}) {
            for (boolean whole : new boolean[] {false, true}) {
                Page p = new Page(12);
                p.page.info.setScrollable(false);
                for (AccessibilityAction a : new ArrayList<>(p.page.info.getActionList())) p.page.info.removeAction(a);
                Node box = node("android.widget.EditText", 100, whole ? 0 : 900, 1000, whole ? VIEW : 1000, "textField").edit().scroll().text("one\ntwo\nthree");
                box.info.addAction(new AccessibilityAction(android.R.id.accessibilityActionScrollDown, null));
                boolean[] asked = {false};
                shadowOf(box.info).setOnPerformActionListener((action, args) -> asked[0] = true);
                p.page.add(box);
                swipesArrive(p.a);
                String args = "{\"return_tree\":false,\"direction\":\"" + dir + "\"}";
                if (whole && dir.equals("up")) {
                    try {
                        fail("" + p.scroll(args));
                    } catch (BridgeException e) {
                        assertEquals("reached_end not_sent", e.code + " " + e.outcome);
                    }
                    continue;
                }
                JSONObject r = p.scroll(args);
                assertEquals(r.toString(), whole ? "accessibility_scroll" : "gesture_swipe", r.getString("method"));
                assertEquals(whole, asked[0]);
            }
        }
    }

    @Test
    public void whatDoesNotSayThatItScrollsIsSwiped() throws Exception {
        Page p = new Page(30);
        for (String[] c : new String[][] {{"down", "480,380,480,320"}, {"up", "480,320,480,380"}, {"right", "768,350,192,350"}, {"left", "192,350,768,350"}}) {
            int id = p.a.service.find(new JSONObject("{\"text\":\"Row 3\",\"max\":1}")).getJSONArray("matches").getJSONObject(0).getInt("node_id");
            try {
                fail("" + p.scroll("{\"node_id\":" + id + ",\"direction\":\"" + c[0] + "\"}"));
            } catch (BridgeException e) {
                assertEquals("not_scrollable not_sent", e.code + " " + e.outcome);
                String[] at = c[1].split(",");
                String hint = e.toJson(true).getString("hint");
                assertTrue(hint, hint.endsWith("phone_scroll {\"x1\":" + at[0] + ",\"y1\":" + at[1] + ",\"x2\":" + at[2] + ",\"y2\":" + at[3] + "}."));
            }
        }
    }

    /** The keyboard is over the lower part of a map: the finger stays above it. Where hardly any is left, nothing is said of a finger. */
    @Test
    public void aSwipeStaysOffTheKeyboard() throws Exception {
        for (int top : new int[] {300, 150}) {
            Page p = new Page(30);
            Node map = node("android.view.View", 0, 100, 900, 460, "map").text("The map");
            Live.rows.put("The map", map);
            p.page.add(map);
            p.root.into(p.a.service.getWindows().get(0));
            p.a.window(AccessibilityWindowInfo.TYPE_INPUT_METHOD, "Keyboard", new Rect(0, top, 1000, 2000), node("android.widget.FrameLayout", 0, top, 1000, 2000, null));
            int id = p.a.service.find(new JSONObject("{\"text\":\"The map\",\"max\":1}")).getJSONArray("matches").getJSONObject(0).getInt("node_id");
            try {
                fail("" + p.scroll("{\"node_id\":" + id + "}"));
            } catch (BridgeException e) {
                assertEquals("" + e.toJson(true), "not_scrollable not_sent", e.code + " " + e.outcome);
                String hint = e.toJson(true).getString("hint");
                assertEquals(hint, top == 300, hint.contains("x1"));
                if (top == 300) assertTrue(hint, hint.contains("\"y1\":260,") && hint.contains("\"y2\":140}"));
            }
        }
    }

    /** While one window goes and the next one comes there is none to look at. */
    @Test
    public void aScrollWithoutAWindowIsNoError() throws Exception {
        Page p = new Page(30);
        swipesArrive(p.a);
        p.a.clear();
        try {
            JSONObject r = p.scroll("{\"return_tree\":false}");
            assertEquals(r.toString(), "gesture_swipe", r.getString("method"));
        } catch (BridgeException e) {
            assertEquals(e.code, BridgeException.NOT_SENT, e.outcome);
        }
    }

    /** The button of a form is under the keyboard, and the words fit the heading, too. */
    @Test
    public void aClickOnAHeadingTellsOfTheButtonOutOfSight() throws Exception {
        // 21 and 22: a page that fits the screen, with the keyboard over half of it and without.
        for (int button : new int[] {5, 20, -20, 21, 22}) {
            Page p = new Page(30);
            swipesArrive(p.a);
            if (button > 20) {
                p.page.info.setScrollable(false);
                for (AccessibilityAction a : new ArrayList<>(p.page.info.getActionList())) p.page.info.removeAction(a);
                p.root.into(p.a.service.getWindows().get(0));
            }
            if (button == 21) p.a.window(AccessibilityWindowInfo.TYPE_INPUT_METHOD, "Keyboard", new Rect(0, VIEW, 1000, 2000),
                    node("android.widget.FrameLayout", 0, VIEW, 1000, 2000, null));
            Live.rows.put("Log in here", p.rows.get(2).text("Log in here"));
            Node row = p.rows.get(Math.abs(button)).text("Log in");
            Live.rows.put("Log in", row);
            if (button > 0) row.click();
            JSONObject r = p.a.service.click(new JSONObject("{\"text_regex\":\"Log in\",\"return_tree\":false}"));
            assertEquals(r.toString(), "sent", r.getString("outcome"));
            assertEquals(r.toString(), button == 5 ? "Log in" : "Log in here", r.getJSONObject("match").getString("text"));
            assertEquals(button + r.toString(), button == 20 || button == 21, r.optString("hint").startsWith("This is plain text. A control that fits is further down"));
        }
    }
}
