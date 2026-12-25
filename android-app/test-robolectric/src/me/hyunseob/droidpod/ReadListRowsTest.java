package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.robolectric.Shadows.shadowOf;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction;
import android.view.accessibility.AccessibilityNodeInfo.CollectionInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.util.ReflectionHelpers;

/** What phone_read_list takes for one row, in lists built as real apps and web pages build them. */
@RunWith(RobolectricTestRunner.class)
public class ReadListRowsTest {
    private static final String APP = "com.example.chat";
    private static final int TOP = 40, BOTTOM = 440;
    private Thread ticker;
    private volatile boolean ticking;

    @Before
    public void freshInstall() {
        TestApp.reset();
        A11y.reset();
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

    /** A plain container, as a div is one. */
    private static Node box(int l, int t, int r, int b, Node... kids) {
        return view("android.view.View", l, t, r, b).add(kids);
    }

    private static Node label(String s, int l, int t, int r, int b) {
        return view("TextView", l, t, r, b).text(s);
    }

    /** A list whose content is laid out from 0 down and shown from offset on, cut off at both edges. */
    private static class Scroller {
        final A11y a = new A11y();
        final Node list;
        /** Web pages list what is out of sight as well, and so does a ScrollView; a list only has views for rows on screen. */
        final boolean web, all;
        final List<Node> rows = new ArrayList<>();
        final Map<Node, Rect> at = new IdentityHashMap<>();
        /** Headers that stick to the top while their section is on screen: how far down they can go. */
        final Map<Node, Integer> sticky = new IdentityHashMap<>();
        int height, offset, scrolls, low = BOTTOM;
        /** How much of what it shows it goes on by. */
        double step = 0.75;

        Scroller(boolean web, String cls, Node... content) {
            this.web = web;
            all = web || cls.equals("ScrollView");
            list = view(cls, 0, TOP, 320, BOTTOM);
            for (Node row : content) {
                rows.add(row);
                keep(row);
                height = Math.max(height, at.get(row).bottom);
            }
            shadowOf(list.info).setOnPerformActionListener((action, args) -> {
                scrolls++;
                int most = (int) ((low - TOP) * step), by = action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ? most : -most;
                standAt(Math.max(0, Math.min(height - (low - TOP), offset + by)));
                return true;
            });
        }

        private void keep(Node n) {
            Rect b = new Rect();
            n.info.getBoundsInScreen(b);
            at.put(n, b);
            if (web) n.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "genericContainer");
            for (Node k : n.kids()) keep(k);
        }

        Scroller shownIn(Node window) {
            standAt(offset);
            a.app("Chat", window == null ? view("FrameLayout", 0, 0, 320, 470).add(list) : window);
            return this;
        }

        /** Ends higher up, as in a low window. */
        Scroller endsAt(int y) {
            low = y;
            list.info.setBoundsInScreen(new Rect(0, TOP, 320, y));
            return this;
        }

        void standAt(int y) {
            offset = y;
            boolean more = height > low - TOP;
            list.info.setScrollable(more);
            offer(more && y < height - (low - TOP), AccessibilityAction.ACTION_SCROLL_FORWARD);
            offer(more && y > 0, AccessibilityAction.ACTION_SCROLL_BACKWARD);
            List<Node> in = new ArrayList<>();
            for (Node row : rows) if (place(row) || all) in.add(row);
            List<AccessibilityNodeInfo> old = ReflectionHelpers.getField(shadowOf(list.info), "children");
            if (old != null) old.clear();
            list.add(in.toArray(new Node[0]));
            if (list.info.getWindow() != null) for (Node row : in) row.into(list.info.getWindow());
        }

        private void offer(boolean yes, AccessibilityAction action) {
            list.info.removeAction(action);
            if (yes) list.info.addAction(action);
        }

        private boolean place(Node n) {
            Rect b = new Rect(at.get(n));
            if (sticky.containsKey(n)) b.offsetTo(b.left, Math.max(b.top, Math.min(offset, sticky.get(n) - b.height())));
            b.offset(0, TOP - offset);
            int top = Math.max(TOP, Math.min(low, b.top)), bottom = Math.max(TOP, Math.min(low, b.bottom));
            n.info.setBoundsInScreen(new Rect(b.left, top, b.right, bottom));
            n.info.setVisibleToUser(bottom > top);
            for (Node k : n.kids()) place(k);
            return bottom > top;
        }

        JSONObject read(String args) throws Exception {
            scrolls = 0;
            return a.service.readList(new JSONObject(args), android.os.SystemClock.uptimeMillis() + 45_000);
        }
    }

    private static List<String> texts(JSONObject r) throws Exception {
        List<String> out = new ArrayList<>();
        JSONArray items = r.getJSONArray("items");
        for (int i = 0; i < items.length(); i++) out.add(items.getJSONObject(i).getString("text"));
        return out;
    }

    private static final String[] DAYS = {"Monday", "Tuesday", "Wednesday", "Thursday"};
    private static final int[] MESSAGES = {9, 2, 7, 5};

    /** What a chat says, message by message; a sender is named once for messages in a row. */
    private static List<String> said() {
        List<String> all = new ArrayList<>();
        for (int d = 0; d < DAYS.length; d++) {
            all.add(DAYS[d]);
            for (int m = 0; m < MESSAGES[d]; m++) all.add(message(d, m));
        }
        return all;
    }

    private static String message(int d, int m) {
        String text = "Message " + d + "-" + m;
        return m % 4 == 3 ? text + " ✓✓" : (m % 3 == 2 ? "" : (m % 3 == 0 ? "Lea" : "Tom") + " | ") + text + " | 1" + d + ":0" + m;
    }

    /** A bubble is as wide as its text; one's own is a single text. */
    private static Node bubble(int d, int m, int y) {
        int right = 120 + (m * 37 + d * 11) % 150;
        if (m % 4 == 3) return label("Message " + d + "-" + m + " ✓✓", 310 - right, y, 310, y + 44);
        Node b = box(10, y, right, y + 44);
        if (m % 3 != 2) b.add(label(m % 3 == 0 ? "Lea" : "Tom", 14, y + 2, 60, y + 14));
        return b.add(label("Message " + d + "-" + m, 14, y + 14, right - 4, y + 30), label("1" + d + ":0" + m, right - 30, y + 30, right - 4, y + 42));
    }

    /** The trial: a day of a chat is a section with all its messages in it, under a date that sticks to the top. */
    private static Scroller webChat() {
        List<Node> days = new ArrayList<>();
        Map<Node, Integer> dates = new IdentityHashMap<>();
        int y = 0;
        for (int d = 0; d < DAYS.length; d++) {
            int end = y + 20 + MESSAGES[d] * 48;
            Node day = box(0, y, 320, end), date = label(DAYS[d], 100, y, 220, y + 16);
            day.add(date);
            for (int m = 0; m < MESSAGES[d]; m++) day.add(bubble(d, m, y + 20 + m * 48));
            days.add(day);
            dates.put(date, end);
            y = end;
        }
        Node in = box(0, 0, 320, y, days.toArray(new Node[0])).click();
        Scroller s = new Scroller(true, "android.view.View", in);
        s.sticky.putAll(dates);
        return s.shownIn(null);
    }

    @Test
    public void aWebChatIsReadMessageByMessage() throws Exception {
        for (String dir : new String[] {"down", "up"}) {
            // From wherever it stands: also where a short day, or the end of a long one, is all there is of it.
            for (int from = 0; from <= 60; from += 12) {
                Scroller chat = webChat();
                chat.standAt(dir.equals("down") ? 0 : chat.height - (BOTTOM - TOP) - from);
                JSONObject r = chat.read("{\"max_scrolls\":30,\"direction\":\"" + dir + "\"}");
                List<String> want = said(), got = texts(r);
                int cut = dir.equals("down") ? 0 : (from + 47) / 48;
                assertEquals(dir + " " + from, want.subList(0, want.size() - cut), got.subList(0, Math.min(got.size(), want.size() - cut)));
                assertTrue(r.toString(), got.size() <= want.size() && r.getBoolean("reached_end"));
                assertFalse(r.toString(), r.getBoolean("truncated"));
                if (dir.equals("down")) break;
            }
        }
    }

    /** The same as an app builds it: every message and every date is a row of the list. */
    @Test
    public void anAppsChatIsReadMessageByMessage() throws Exception {
        for (String dir : new String[] {"down", "up"}) {
            List<Node> rows = new ArrayList<>();
            int y = 0;
            for (int d = 0; d < DAYS.length; d++) {
                rows.add(view("FrameLayout", 0, y, 320, y + 20).add(label(DAYS[d], 100, y + 2, 220, y + 18)));
                y += 20;
                for (int m = 0; m < MESSAGES[d]; m++, y += 48) {
                    rows.add(view("LinearLayout", 0, y, 320, y + 48).add(view("ImageView", 0, y, 8, y + 8), bubble(d, m, y)));
                }
            }
            Scroller chat = new Scroller(false, "androidx.recyclerview.widget.RecyclerView", rows.toArray(new Node[0]));
            chat.list.info.setCollectionInfo(CollectionInfo.obtain(rows.size(), 1, false));
            chat.shownIn(null).standAt(dir.equals("down") ? 0 : chat.height - (BOTTOM - TOP));
            assertEquals(dir, said(), texts(chat.read("{\"max_scrolls\":30,\"direction\":\"" + dir + "\"}")));
        }
    }

    /** A post: who wrote it, the text, a picture, a bar of buttons, and a few comments below. */
    private static Node post(int i, int y, int height, int comments) {
        int end = y + height;
        Node post = box(0, y, 320, end).add(
                box(0, y, 320, y + 30, view("ImageView", 4, y + 4, 26, y + 26), label("Writer " + i, 30, y, 120, y + 14), label(i + " min", 30, y + 14, 80, y + 28)),
                label("Text of post " + i, 0, y + 30, 320, y + 60),
                view("ImageView", 0, y + 60, 320, end - 30 - comments * 24).desc("Picture " + i),
                box(0, end - 30 - comments * 24, 320, end - comments * 24,
                        view("Button", 0, end - 30 - comments * 24, 80, end - comments * 24).text("Like").click(),
                        view("Button", 100, end - 30 - comments * 24, 180, end - comments * 24).text("Reply").click()));
        for (int c = 0; c < comments; c++) {
            int top = end - (comments - c) * 24;
            post.add(box(0, top, 200 + c * 30, top + 24, label("Fan " + c, 0, top, 60, top + 24), label("Nice " + i + c, 60, top, 200 + c * 30, top + 24)));
        }
        return post;
    }

    /** What is one post today stays one, also beside others that are high enough to look like a section. */
    @Test
    public void aPostOfAFeedStaysOneRow() throws Exception {
        for (int comments = 0; comments <= 3; comments++) {
            List<Node> posts = new ArrayList<>();
            List<String> want = new ArrayList<>();
            int y = 0;
            for (int i = 0; i < 8; i++) {
                int height = 180 + 12 * (i % 4) + comments * 24;
                posts.add(post(i, y, height, comments));
                y += height + 8;
                StringBuilder w = new StringBuilder("Writer " + i + " | " + i + " min | Text of post " + i + " | Like | Reply");
                for (int c = 0; c < comments; c++) w.append(" | Fan ").append(c).append(" | Nice ").append(i).append(c);
                want.add(w.toString());
            }
            assertEquals(comments + " comments", want,
                    texts(new Scroller(true, "android.view.View", posts.toArray(new Node[0])).shownIn(null).read("{\"max_scrolls\":30}")));
        }
    }

    /** A list of plain text, as a page has it. */
    private static Node bullets(int y, int count, String name) {
        Node list = view("ListView", 0, y, 320, y + count * 30);
        list.info.setCollectionInfo(CollectionInfo.obtain(count, 1, false));
        for (int i = 0; i < count; i++) list.add(label(name + i, 0, y + i * 30, 320, y + i * 30 + 30));
        return list;
    }

    /** A page that is one list of plain text is read row by row; a list in a comment belongs to the comment. */
    @Test
    public void aPageThatIsOneListOfPlainText() throws Exception {
        List<String> want = new ArrayList<>();
        for (int i = 0; i < 40; i++) want.add("Word " + i);
        assertEquals(want, texts(new Scroller(true, "android.view.View", bullets(0, 40, "Word ")).shownIn(null).read("{\"max_scrolls\":30}")));
        for (int count = 2; count <= 9; count++) {
            List<Node> comments = new ArrayList<>();
            want.clear();
            int y = 0;
            for (int i = 0; i < 4; i++) {
                int end = y + 60 + count * 30;
                comments.add(box(0, y, 320, end).add(label("Fan " + i, 0, y, 320, y + 30), label("Text " + i, 0, y + 30, 320, y + 60), bullets(y + 60, count, "Point " + i)));
                y = end + 8;
                StringBuilder w = new StringBuilder("Fan " + i + " | Text " + i);
                for (int b = 0; b < count; b++) w.append(" | Point ").append(i).append(b);
                want.add(w.toString());
            }
            assertEquals(count + " points", want,
                    texts(new Scroller(true, "android.view.View", comments.toArray(new Node[0])).shownIn(null).read("{\"max_scrolls\":30}")));
        }
    }

    /** A table that reuses its rows, as AG Grid does, has them in any order in the page. */
    @Test
    public void theRowsOfATableAreReadFromTheTopDown() throws Exception {
        for (String dir : new String[] {"down", "up"}) {
            List<String> want = new ArrayList<>();
            Node[] rows = new Node[40];
            for (int i = 0; i < rows.length; i++) {
                want.add("Row " + i);
                // Each shares a pixel with the next, as places are rounded outwards.
                rows[i * 7 % rows.length] = label("Row " + i, 0, i * 42, 320, i * 42 + 43);
            }
            Scroller table = new Scroller(true, "GridView", rows).shownIn(null);
            table.standAt(dir.equals("down") ? 0 : table.height - (BOTTOM - TOP));
            assertEquals(dir, want, texts(table.read("{\"max_scrolls\":30,\"direction\":\"" + dir + "\"}")));
        }
    }

    /** Settings under headings: a section as high as the list is opened, and then the small ones are, too. */
    @Test
    public void sectionsOfAPageAreOpenedAlike() throws Exception {
        for (String limit : new String[] {"", ",\"max_items\":6"}) {
            List<Node> sections = new ArrayList<>();
            List<String> want = new ArrayList<>();
            int y = 0;
            for (int size : new int[] {3, 9, 2, 1}) {
                Node section = box(0, y, 320, y + 24 + size * 50, label("Section " + size, 0, y, 200, y + 24));
                want.add("Section " + size);
                for (int i = 0; i < size; i++) {
                    int top = y + 24 + i * 50;
                    section.add(box(0, top, 320, top + 50, label("Setting " + size + i, 0, top, 200, top + 24), label("On", 0, top + 24, 60, top + 48)));
                    want.add("Setting " + size + i + " | On");
                }
                sections.add(section);
                y += 24 + size * 50;
            }
            JSONObject r = new Scroller(true, "android.view.View", sections.toArray(new Node[0])).shownIn(null).read("{\"max_scrolls\":30" + limit + "}");
            // They are what the limit counts, also those that were opened later.
            assertEquals(limit.isEmpty() ? want : want.subList(0, 6), texts(r));
            assertEquals(r.toString(), !limit.isEmpty(), r.getBoolean("truncated"));
        }
    }

    /** Where a block of messages stays one row its texts are all there, and a row too long for the answer says so. */
    @Test
    public void namesInOneRowAreSaidAgain() throws Exception {
        Node card = view("LinearLayout", 0, 0, 320, 100).add(
                view("LinearLayout", 0, 0, 320, 40).text("Lea").add(label("Lea", 0, 0, 40, 20), label("Hi", 40, 0, 80, 20)),
                label("Tom", 0, 40, 40, 60), label("Hello", 40, 40, 80, 60), label("Lea", 0, 60, 40, 80), label("Bye", 40, 60, 80, 80));
        Node many = view("LinearLayout", 0, 100, 320, 200);
        for (int i = 0; i < 201; i++) many.add(label("Tag " + i, i, 100, i + 1, 200));
        for (boolean both : new boolean[] {false, true}) {
            Scroller s = both ? new Scroller(false, "ListView", card, many) : new Scroller(false, "ListView", card);
            JSONObject r = s.shownIn(null).read("{}");
            assertEquals("Lea | Hi | Tom | Hello | Lea | Bye", texts(r).get(0));
            assertEquals(r.toString(), both, r.getBoolean("truncated"));
            assertTrue(r.toString(), r.getBoolean("reached_end"));
        }
    }

    /** A paragraph of an article, with a label for every link in it and for what is between them, comes whole; what does not says how long it is. */
    @Test
    public void aParagraphIsNotCutUnsaid() throws Exception {
        char[] a = new char[4000], b = new char[7000];
        Arrays.fill(a, 'a');
        Arrays.fill(b, 'b');
        Node links = box(0, 0, 320, 250);
        List<String> pieces = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            pieces.add((i % 2 == 0 ? "words " : "link ") + i);
            links.add(label(pieces.get(i), i * 5, 0, i * 5 + 5, 250));
        }
        Node paragraph = box(0, 250, 320, 500, label(new String(a), 0, 250, 320, 500));
        JSONObject r = new Scroller(true, "android.view.View", links, paragraph).shownIn(null).read("{}");
        assertEquals(Arrays.asList(String.join(" | ", pieces), new String(a)), texts(r));
        assertFalse(r.toString(), r.getBoolean("truncated") || r.toString().contains("text_length"));

        Node longer = box(0, 500, 320, 750, label(new String(b) + " the end", 0, 500, 320, 750));
        r = new Scroller(true, "android.view.View", links, paragraph, longer).shownIn(null).read("{\"stop_on_text\":\"the end\"}");
        JSONObject last = r.getJSONArray("items").getJSONObject(2);
        assertEquals(new String(b, 0, 5000) + "…", last.getString("text"));
        assertEquals(7008, last.getInt("text_length"));
        assertTrue(r.toString(), r.getBoolean("truncated"));
        assertEquals("stop_on_text", r.getString("stopped_by"));

        // A pattern is looked for in all that the row shows; its start is no other place's start.
        Node news = box(0, 0, 320, 400, label(new String(a, 0, 3000) + " Ends 2026 " + new String(a, 0, 500), 0, 0, 320, 400));
        for (String[] stop : new String[][] {{"Ends \\\\d+", "stop_regex"}, {"^Ends", "end"}, {"2026$", "end"}}) {
            r = new Scroller(true, "android.view.View", news, box(0, 400, 320, 800, label("More", 0, 400, 320, 800))).shownIn(null)
                    .read("{\"stop_regex\":\"" + stop[0] + "\"}");
            assertEquals(stop[0], stop[1], r.getString("stopped_by"));
        }

        // So many of them would be too much for one answer: the later ones get shorter.
        List<Node> many = new ArrayList<>();
        for (int i = 0; i < 20; i++) many.add(box(0, i * 40, 320, i * 40 + 40, label(i + " " + new String(a), 0, i * 40, 320, i * 40 + 40)));
        JSONArray items = new Scroller(true, "android.view.View", many.toArray(new Node[0])).shownIn(null).read("{}").getJSONArray("items");
        assertEquals(20, items.length());
        assertFalse(items.getJSONObject(14).has("text_length"));
        assertEquals(4003, items.getJSONObject(15).getInt("text_length"));
        assertEquals(1001, items.getJSONObject(19).getString("text").length());
    }

    /** A city and its time zone below it, as in the clock of One UI. */
    private static Node[] cities(int count) {
        Node[] rows = new Node[count];
        for (int i = 0; i < count; i++) {
            int y = TOP + i * 62;
            rows[i] = view("LinearLayout", 0, y, 320, y + 60).click().add(label("City " + i, 0, y + 4, 200, y + 28), label("GMT+" + i, 0, y + 32, 200, y + 56));
        }
        return rows;
    }

    /** That list goes on by exactly what it shows: a row at its edge came as two, or without its name. */
    @Test
    public void aRowThatIsCutOffOnBothScreensIsWhole() throws Exception {
        List<String> want = new ArrayList<>();
        for (int i = 0; i < 40; i++) want.add("City " + i + " | GMT+" + i);
        for (boolean web : new boolean[] {false, true}) {
            for (int start : new int[] {0, 20, 34, 50}) {
                Scroller s = new Scroller(web, web ? "android.webkit.WebView" : "androidx.recyclerview.widget.RecyclerView", cities(40));
                s.step = 1;
                s.offset = start;
                s.shownIn(null);
                JSONObject r = s.a.service.readList(new JSONObject("{\"max_scrolls\":30}"), android.os.SystemClock.uptimeMillis() + 45_000);
                assertEquals(web + " from " + start + ": " + r, want, texts(r));
            }
        }
        // Behind the keyboard, or beside something that the app itself hides.
        Scroller s = new Scroller(false, "androidx.recyclerview.widget.RecyclerView", cities(40));
        s.shownIn(null);
        s.list.kids().get(5).kids().get(1).invisible();
        s.list.kids().get(2).kids().get(1).invisible();
        s.a.window(AccessibilityWindowInfo.TYPE_INPUT_METHOD, "Keyboard", new Rect(0, TOP + 5 * 62 + 30, 320, 470), null);
        List<AccessibilityWindowInfo> ws = new ArrayList<>(s.a.service.getWindows());
        java.util.Collections.reverse(ws);
        shadowOf(s.a.service).setWindows(ws);
        List<String> said = texts(s.read("{\"max_scrolls\":0}"));
        assertEquals("City 5 | GMT+5", said.get(5));
        assertEquals("City 2", said.get(2));

        // A taskbar can lie over what two rows say, one of them wholly inside the list; here on both screens.
        for (String dir : new String[] {"down", "up", "down by its id", "up by its id"}) {
            for (int start : new int[] {3 * 62 + 4, 34 * 62 - 400}) {
                s = new Scroller(false, "androidx.recyclerview.widget.RecyclerView", cities(40)) {
                    @Override
                    void standAt(int y) {
                        super.standAt(y);
                        Rect b = new Rect();
                        for (Node row : list.kids()) {
                            for (Node k : row.kids()) {
                                k.info.getBoundsInScreen(b);
                                if (b.top >= BOTTOM - 80 || b.bottom <= TOP + 30) k.invisible();
                            }
                            row.info.getBoundsInScreen(b);
                            if (b.top >= BOTTOM - 80 || b.bottom <= TOP + 30) row.invisible();
                        }
                    }
                };
                s.list.info.setCollectionInfo(AccessibilityNodeInfo.CollectionInfo.obtain(40, 1, false));
                for (Node row : s.rows) row.id(APP + ":id/city");
                s.step = 1;
                s.offset = start;
                s.shownIn(null);
                s.a.window(AccessibilityWindowInfo.TYPE_SYSTEM, "Taskbar", new Rect(0, BOTTOM - 80, 320, 470), null);
                s.a.window(AccessibilityWindowInfo.TYPE_SYSTEM, "Status", new Rect(0, 0, 320, TOP + 30), null);
                ws = new ArrayList<>(s.a.service.getWindows());
                java.util.Collections.reverse(ws);
                shadowOf(s.a.service).setWindows(ws);
                String named = dir.contains("id") ? ",\"item_res_id\":\"city\"" : "";
                JSONArray items = s.read("{\"max_scrolls\":0" + named + "}").getJSONArray("items");
                int hidden = 0;
                for (int i = 0; i < items.length(); i++) {
                    JSONObject one = items.getJSONObject(i);
                    JSONArray b = one.getJSONArray("bounds");
                    boolean covered = one.optBoolean("offscreen");
                    assertEquals(one.toString(), covered, b.length() == 0);
                    assertTrue("no place to tap: " + one, covered || b.getInt(1) < BOTTOM - 80 && b.getInt(3) > TOP + 30);
                    if (covered) hidden++;
                }
                assertTrue(items.toString(), hidden > 0 || start != 3 * 62 + 4);
                JSONObject r = s.read("{\"max_scrolls\":30,\"direction\":\"" + dir.split(" ")[0] + "\"" + named + "}");
                said = texts(r);
                // Those with a text in the list, be it behind one of the bars.
                boolean up = dir.startsWith("up");
                int from = up ? 0 : (start - 96) / 62 + 1, to = up ? (start + 355) / 62 + 1 : 40;
                assertEquals(dir + " from " + start + ": " + r, want.subList(from, to), said);
            }
        }

        // A small window over rows in the middle: they keep their places.
        s = new Scroller(false, "androidx.recyclerview.widget.RecyclerView", cities(40));
        s.list.info.setCollectionInfo(AccessibilityNodeInfo.CollectionInfo.obtain(40, 1, false));
        for (Node row : s.rows) row.id(APP + ":id/city");
        s.shownIn(null);
        for (Node row : s.rows.subList(2, 4)) {
            row.invisible();
            for (Node k : row.kids()) k.invisible();
        }
        s.a.window(AccessibilityWindowInfo.TYPE_SYSTEM, "Video", new Rect(0, 2 * TOP + 2 * 62, 320, 2 * TOP + 4 * 62), null);
        ws = new ArrayList<>(s.a.service.getWindows());
        java.util.Collections.reverse(ws);
        shadowOf(s.a.service).setWindows(ws);
        for (String named : new String[] {"", ",\"item_res_id\":\"city\""}) {
            said = texts(s.read("{\"max_scrolls\":0" + named + "}"));
            assertEquals(named, want.subList(0, 5), said.subList(0, 5));
        }
    }

    private static Node[] contacts(int count) {
        Node[] rows = new Node[count];
        for (int i = 0; i < count; i++) {
            rows[i] = view("LinearLayout", 0, i * 40, 320, i * 40 + 40).click().add(label("Person " + i, 40, i * 40, 200, i * 40 + 40));
        }
        return rows;
    }

    /** A list that fits on the screen does not scroll: it is read as it is, and nothing is swiped. */
    @Test
    public void aListThatFitsIsReadWithoutAScroll() throws Exception {
        for (String cls : new String[] {"androidx.recyclerview.widget.RecyclerView", "ListView", "android.view.View"}) {
            for (int count = 1; count <= 2; count++) {
                for (String args : new String[] {"{}", "{\"within\":\"#list\"}", "{\"max_scrolls\":0}", "{\"direction\":\"up\"}"}) {
                    Scroller s = new Scroller(false, cls, contacts(count));
                    s.list.id(APP + ":id/list");
                    // LazyColumn does not say how many rows it has.
                    if (!cls.equals("ListView")) s.list.info.setCollectionInfo(CollectionInfo.obtain(cls.contains("View.") ? count : -1, 1, false));
                    Node chips = view("androidx.recyclerview.widget.RecyclerView", 0, 0, 320, 40).scroll().add(view("Button", 0, 0, 100, 40).text("All"));
                    chips.info.setCollectionInfo(CollectionInfo.obtain(1, 8, false));
                    chips.info.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD);
                    s.shownIn(view("FrameLayout", 0, 0, 320, 470).add(chips, s.list));
                    JSONObject r = s.read(args);
                    String what = cls + count + args + r;
                    assertEquals(what, count == 1 ? Arrays.asList("Person 0") : Arrays.asList("Person 0", "Person 1"), texts(r));
                    assertEquals(what, 0, r.getInt("scrolls") + s.scrolls);
                    assertTrue(what, r.getBoolean("reached_end"));
                    assertEquals(what, "end", r.getString("stopped_by"));
                    assertEquals(what, "not_sent", r.getString("outcome"));
                    assertFalse(what, r.getBoolean("truncated") || r.has("starts_midway"));
                    assertTrue(what, r.getJSONArray("items").getJSONObject(0).has("bounds"));
                }
            }
        }
    }

    /** Rows that come in while it is looked at are read as well. */
    @Test
    public void aListThatIsStillLoadingIsLookedAtTwice() throws Exception {
        Scroller s = new Scroller(false, "androidx.recyclerview.widget.RecyclerView", label("Loading", 0, 0, 320, 40));
        s.list.info.setCollectionInfo(CollectionInfo.obtain(1, 1, false));
        s.shownIn(null);
        Scroller now = new Scroller(false, "ListView", contacts(30));
        long came = android.os.SystemClock.uptimeMillis() + 900;
        Thread app = new Thread(() -> {
            while (android.os.SystemClock.uptimeMillis() < came) Thread.yield();
            s.rows.clear();
            s.rows.addAll(now.rows);
            s.at.putAll(now.at);
            s.height = now.height;
            s.standAt(0);
        });
        app.start();
        JSONObject r = s.read("{\"max_scrolls\":30}");
        app.join();
        assertEquals(r.toString(), 30, r.getInt("count"));
        assertEquals("Person 0", texts(r).get(0));
    }

    /** One view in the other, the first outermost, all as large as what they hold. */
    private static Node around(Node in, String... classes) {
        Rect b = new Rect();
        in.info.getBoundsInScreen(b);
        for (int i = classes.length - 1; i >= 0; i--) in = view(classes[i], b.left, b.top, b.right, b.bottom).add(in);
        return in;
    }

    private static final String RECYCLER = "androidx.recyclerview.widget.RecyclerView";

    /** Headings and settings by turns, each a row, in a list as high as they are. */
    private static Node settings(String cls, int y, int count, List<String> want) {
        Node list = view(cls, 0, y, 320, y + count * 40);
        list.info.setCollectionInfo(cls.equals(RECYCLER) ? CollectionInfo.obtain(count, 1, false) : CollectionInfo.obtain(-1, -1, false));
        for (int i = 0; i < count; i++) {
            int top = y + i * 40;
            boolean heading = i % 3 == 0;
            Node row = view("LinearLayout", 0, top, 320, top + 40), in = view("RelativeLayout", 10, top, 310, top + 40);
            in.add(label((heading ? "Heading " : "Setting ") + i, 10, top + 4, 310, top + 20));
            if (!heading) in.add(label("On", 10, top + 20, 60, top + 36));
            if (!heading) row.click();
            row.info.setCollectionItemInfo(AccessibilityNodeInfo.CollectionItemInfo.obtain(i, 1, 0, 1, false));
            list.add(row.add(in));
            want.add(heading ? "Heading " + i : "Setting " + i + " | On");
        }
        return list;
    }

    /** A page as the phone tells it: a title that folds away by 61 when it is scrolled, and what is below it. */
    private static Scroller titled(Node... below) {
        Node bar = around(view("android.view.ViewGroup", 0, 0, 320, 34).add(view("ImageButton", 4, 0, 30, 34).desc("Navigate up").click()), "LinearLayout", "FrameLayout");
        bar.kids().get(0).info.setBoundsInScreen(new Rect(0, 0, 320, 96));
        bar.info.setBoundsInScreen(new Rect(0, 0, 320, 96));
        bar.kids().get(0).add(label("Title", 10, 60, 100, 90));
        List<Node> all = new ArrayList<>(Arrays.asList(bar));
        all.addAll(Arrays.asList(below));
        Scroller s = new Scroller(false, "ScrollView", all.toArray(new Node[0]));
        s.height = BOTTOM - TOP + 61;
        return s.shownIn(null);
    }

    private static final String[] FRAMES = {"FrameLayout", "LinearLayout", "FrameLayout", "LinearLayout", "FrameLayout"};

    /** The list of a page of Settings that fits does not scroll, the page around it does; and it lies five views deep. */
    @Test
    public void aShortListBelowATitleIsReadRowByRow() throws Exception {
        for (String dir : new String[] {"down", "up"}) {
            for (int count = 2; count <= 9; count++) {
                List<String> want = new ArrayList<>(Arrays.asList("Title"));
                Scroller s = titled(around(settings(RECYCLER, 96, count, want), FRAMES));
                if (dir.equals("up")) s.standAt(61);
                JSONObject r = s.read("{\"direction\":\"" + dir + "\"}");
                assertEquals(dir + count + r, want, texts(r));
                assertTrue(r.toString(), r.getBoolean("reached_end"));
                assertFalse(r.toString(), r.getBoolean("truncated"));
            }
        }
    }

    /** What follows the list, in sight or not, is no part of it: the buttons of a sheet lie below the apps, or over the last ones. */
    @Test
    public void whatIsBelowAShortListIsAnItemOfItsOwn() throws Exception {
        for (String dir : new String[] {"down", "up"}) {
            for (int top = 210; top <= 430; top += 10) {
                List<String> want = new ArrayList<>(Arrays.asList("Title"));
                Node list = around(settings(RECYCLER, 96, 3, want), FRAMES), after = view("LinearLayout", 0, top, 320, top + 30).add(
                        view("Button", 100, top, 200, top + 30).text("Just once").click(), view("Button", 200, top, 300, top + 30).text("Always").click());
                want.add("Just once | Always");
                Scroller s = titled(list, after);
                if (dir.equals("up")) s.standAt(61);
                JSONObject r = s.read("{\"direction\":\"" + dir + "\"}");
                assertEquals(dir + top + r, want, texts(r));
            }
        }
    }

    /** The same page in half a window: its list scrolls there, and is more than twice as wide as high. */
    @Test
    public void aLowListBelowATitleIsReadToItsEnd() throws Exception {
        List<String> want = new ArrayList<>();
        Scroller s = new Scroller(false, RECYCLER, settings(RECYCLER, 0, 8, want).kids().toArray(new Node[0])).endsAt(180);
        s.list.info.setCollectionInfo(CollectionInfo.obtain(8, 1, false));
        Node page = view("ScrollView", 0, 0, 320, 180).scroll().add(view("LinearLayout", 0, 0, 320, 40).add(label("Title", 0, 0, 100, 40)), around(s.list, FRAMES));
        page.info.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD);
        JSONObject r = s.shownIn(view("FrameLayout", 0, 0, 320, 470).add(page)).read("{}");
        assertEquals(r.toString(), want, texts(r));
        assertTrue(r.toString(), r.getBoolean("reached_end"));
    }

    /** The apps to share with: a ListView in a pager in tabs, between other parts of the sheet. It shows one row at first, or more. */
    @Test
    public void theAppsOfAShareSheetAreReadOneByOne() throws Exception {
        for (int top = 110; top <= 370; top += 20) {
            List<String> want = new ArrayList<>(Arrays.asList("Share with Notes | Just once | Always", "Use a different app"));
            Node head = view("LinearLayout", 0, 0, 320, 60).add(
                    view("LinearLayout", 0, 0, 320, 30).add(view("ImageView", 0, 0, 30, 30), label("Share with Notes", 30, 0, 200, 30)),
                    view("LinearLayout", 0, 30, 320, 60).add(view("Button", 100, 30, 200, 60).text("Just once").click(), view("Button", 200, 30, 300, 60).text("Always").click()));
            Node other = view("FrameLayout", 0, 62, 320, 100).add(label("Use a different app", 0, 62, 320, 100));
            Node apps = around(settings("ListView", top, 3, want), "TabHost", "LinearLayout", "FrameLayout", "com.android.internal.widget.ViewPager", "RelativeLayout");
            Scroller s = new Scroller(false, "ScrollView", head, view("android.view.View", 0, 60, 320, 62), other, apps, view("android.view.View", 0, top + 120, 320, top + 121));
            s.height = Math.max(s.height, BOTTOM - TOP + 20);
            JSONObject r = s.shownIn(null).read("{}");
            assertEquals(top + ": " + r, want, texts(r));
        }
    }

    private static String oneOf(List<String> rows) {
        List<String> once = new ArrayList<>();
        for (String row : rows) for (String s : row.split(" \\| ")) once.add(s);
        return String.join(" | ", once);
    }

    /** A list in a card, and a carousel, is a part of what it lies in, as it was. */
    @Test
    public void aSmallListInACardStaysInIt() throws Exception {
        List<String> in = new ArrayList<>();
        // With a heading of its own.
        Node card = view("FrameLayout", 0, 96, 320, 260).add(view("LinearLayout", 0, 96, 320, 260).add(
                label("Card", 0, 96, 320, 116), around(settings(RECYCLER, 120, 3, in), "FrameLayout")));
        assertEquals(Arrays.asList("Title", "Card | " + oneOf(in)), texts(titled(card).read("{}")));
        // Side by side.
        Node shelf = view(RECYCLER, 0, 96, 320, 200);
        shelf.info.setCollectionInfo(CollectionInfo.obtain(1, 3, false));
        for (int i = 0; i < 3; i++) shelf.add(view("LinearLayout", i * 100, 96, i * 100 + 100, 200).click().add(label("Film " + i, i * 100, 96, i * 100 + 90, 120)));
        assertEquals(Arrays.asList("Title", "Film 0 | Film 1 | Film 2"), texts(titled(around(shelf, FRAMES)).read("{}")));
        // Text alone, where a list would be.
        assertEquals(Arrays.asList("Title", "No apps."), texts(titled(around(label("No apps.", 0, 96, 320, 300), FRAMES)).read("{}")));
        // The last field of a form.
        in.clear();
        Node form = view("LinearLayout", 0, 0, 320, 420).add(
                view("LinearLayout", 0, 0, 320, 60).add(label("Name", 0, 0, 100, 60), label("Lea", 100, 0, 320, 60)),
                view("LinearLayout", 0, 60, 320, 120).add(label("Town", 0, 60, 100, 120), label("Ulm", 100, 60, 320, 120)),
                around(settings(RECYCLER, 280, 3, in), "FrameLayout", "LinearLayout"));
        assertEquals(Arrays.asList("Name | Lea", "Town | Ulm", oneOf(in)), texts(new Scroller(false, "ScrollView", form).shownIn(null).read("{}")));
        // Rows of a list, each with a list in it.
        Node[] cards = new Node[6];
        List<String> want = new ArrayList<>();
        for (int i = 0; i < cards.length; i++) {
            in.clear();
            cards[i] = around(settings(RECYCLER, i * 130, 3, in), "FrameLayout", "LinearLayout");
            cards[i].info.setCollectionItemInfo(AccessibilityNodeInfo.CollectionItemInfo.obtain(i, 1, 0, 1, false));
            want.add(oneOf(in));
        }
        Scroller feed = new Scroller(false, RECYCLER, cards);
        feed.list.info.setCollectionInfo(CollectionInfo.obtain(cards.length, 1, false));
        JSONObject r = feed.shownIn(null).read("{}");
        assertEquals(r.toString(), want.get(0), texts(r).get(0));
        assertEquals(r.toString(), 1, new java.util.HashSet<>(texts(r)).size());
    }

    /** Chrome tells one column for each ul, also for one that goes sideways, and a ViewPager2 for its only page: neither is the page around it. */
    @Test
    public void whatGoesSidewaysIsNotReadForThePageAroundIt() throws Exception {
        for (boolean web : new boolean[] {true, false}) {
            Node shelf = view(web ? "ListView" : "androidx.viewpager.widget.ViewPager", 0, 40, 320, web ? 250 : 190).scroll();
            shelf.info.setCollectionInfo(CollectionInfo.obtain(web ? 6 : 0, 1, false));
            if (web) shelf.info.addAction(AccessibilityAction.ACTION_SCROLL_FORWARD);
            if (web) shelf.info.addAction(AccessibilityAction.ACTION_SCROLL_RIGHT);
            for (int i = 0; i < (web ? 2 : 1); i++) {
                int l = i * 190, r = web ? Math.min(320, l + 190) : 320;
                shelf.add(box(l, 40, r, web ? 250 : 190, label("Picture " + i, l, 40, r, 60)));
            }
            List<String> want = new ArrayList<>(Arrays.asList("Shoes", web ? "Picture 0 | Picture 1" : "Picture 0"));
            List<Node> page = new ArrayList<>(Arrays.asList(label("Shoes", 0, 0, 320, 40), shelf));
            for (int i = 0; i < 9; i++) {
                int y = (web ? 250 : 190) + i * 80;
                page.add(box(0, y, 320, y + 80, label("Shoe " + i, 0, y, 320, y + 30), view("Button", 0, y + 40, 80, y + 80).text("Buy").click()));
                want.add("Shoe " + i + " | Buy");
            }
            Scroller s = new Scroller(web, web ? "android.view.View" : "ScrollView", page.toArray(new Node[0]));
            if (!web) s.endsAt(TOP + 300);
            JSONObject r = s.shownIn(null).read("{\"max_scrolls\":30}");
            assertEquals(r.toString(), want, texts(r));
        }
    }

    /** Cells of one size, line by line from the top, as Android tells them whichever way they go. */
    private static Node[] cells(int count, int perLine, int w, int h) {
        Node[] cells = new Node[count];
        for (int i = 0; i < count; i++) {
            int l = i % perLine * w, t = i / perLine * h, r = Math.min(320, l + w);
            cells[i] = view("LinearLayout", l, t, r, t + h).click().add(label("Cell " + i, l, t, r, t + 20));
            cells[i].info.setBoundsInParent(new Rect(0, 0, w, h));
        }
        return cells;
    }

    /** In the upper half of a split or half-folded phone a list is more than twice as wide as high, and goes down all the same. */
    @Test
    public void inALowWindowWhatGoesDownIsScrolledDown() throws Exception {
        for (String shape : new String[] {"rows", "told", "endless", "told grid", "told grid of six", "grid", "spaced grid", "headed grid", "last of a day", "page", "high rows"}) {
            boolean grid = shape.contains("grid"), six = shape.endsWith("six"), high = shape.equals("high rows");
            Node[] cells = grid ? cells(six ? 60 : 24, 3, 106, 40) : cells(24, 1, 320, high ? 300 : 40);
            if (shape.equals("headed grid")) {
                cells[0] = view("LinearLayout", 0, 0, 320, 40).add(label("Today", 0, 0, 100, 20));
                cells[1] = cells[2] = null;
            }
            if (shape.equals("spaced grid")) {
                // Room at both sides, and one line of it in view.
                for (int i = 0; i < 24; i++) {
                    int l = 20 + i % 3 * 95, t = i / 3 * 140;
                    cells[i] = view("LinearLayout", l, t, l + 85, t + 135).click().add(label("Cell " + i, l, t, l + 85, t + 20));
                }
            }
            if (shape.equals("last of a day")) cells[0] = view("ImageView", 0, 0, 80, 40).click().add(label("Photo", 0, 0, 80, 20));
            cells = Arrays.stream(cells).filter(c -> c != null).toArray(Node[]::new);
            Scroller s = new Scroller(false, shape.equals("page") ? "ScrollView" : RECYCLER, cells).endsAt(TOP + 130);
            s.list.info.setBoundsInParent(new Rect(0, 0, 320, 130));
            if (shape.startsWith("told")) s.list.info.setCollectionInfo(CollectionInfo.obtain(six ? 20 : grid ? 8 : 24, six ? 6 : grid ? 3 : 1, false));
            if (shape.equals("endless")) s.list.info.setCollectionInfo(CollectionInfo.obtain(-1, 1, false));
            s.shownIn(null);
            JSONObject r = s.a.service.scroll(new JSONObject("{\"direction\":\"down\"}"), android.os.SystemClock.uptimeMillis() + 45_000);
            assertFalse(shape + r, r.has("reached_end"));
            assertEquals(shape + r, 97, s.offset);
            if (shape.equals("spaced grid")) {
                // The first line has just gone over the edge, and its views are still there.
                Node[] gone = new Node[3];
                for (int i = 0; i < 3; i++) gone[i] = view("LinearLayout", 0, TOP, 0, TOP);
                s.standAt(140);
                List<AccessibilityNodeInfo> now = ReflectionHelpers.getField(shadowOf(s.list.info), "children");
                List<AccessibilityNodeInfo> seen = new ArrayList<>(now);
                now.clear();
                s.list.add(gone);
                now.addAll(seen);
                s.a.service.scroll(new JSONObject("{\"direction\":\"down\",\"return_tree\":false}"), android.os.SystemClock.uptimeMillis() + 45_000);
                assertEquals("over the edge", 237, s.offset);
            }
            if (high) continue;
            s.standAt(0);
            r = s.read("{\"max_scrolls\":30}");
            assertTrue(shape + r, r.getBoolean("reached_end"));
            String all = String.join("; ", texts(r));
            for (Node c : cells) assertTrue(shape + r, all.contains(c.kids().get(0).info.getText()));
        }
    }

    /** What lies side by side is left alone, also in several lines, and the pages of a launcher. */
    @Test
    public void inALowWindowWhatGoesSidewaysIsNotScrolledDown() throws Exception {
        for (String shape : new String[] {"line", "lines", "told lines", "large cells", "scrolled a little", "one column", "one page", "launcher"}) {
            Node[] cells;
            if (shape.equals("line")) cells = cells(4, 4, 100, 120);
            else if (shape.equals("one column")) cells = cells(3, 1, 320, 40);
            else if (shape.equals("one page") || shape.equals("launcher")) cells = cells(1, 1, 320, 130);
            else cells = shape.equals("large cells") ? cells(4, 2, 270, 60) : cells(8, 4, 100, 60);
            if (shape.equals("scrolled a little")) {
                for (int i = 0; i < 8; i++) {
                    int l = i % 4 == 0 ? 0 : i % 4 * 100 - 90, t = i / 4 * 60;
                    cells[i] = view("LinearLayout", l, t, i % 4 * 100 + 10, t + 60).click();
                }
            }
            Scroller s = new Scroller(false, shape.equals("launcher") ? "ScrollView" : RECYCLER, cells).endsAt(TOP + 130);
            s.list.info.setBoundsInParent(new Rect(0, 0, 320, 130));
            int lines = shape.equals("one column") ? 3 : 2;
            if (cells.length > 1 && !shape.equals("line") && !shape.equals("lines")) s.list.info.setCollectionInfo(CollectionInfo.obtain(lines, 6, false));
            if (shape.equals("launcher")) s.list.info.addAction(AccessibilityAction.ACTION_PAGE_RIGHT);
            s.height = 400;
            s.shownIn(null);
            try {
                s.a.service.scroll(new JSONObject("{\"direction\":\"down\"}"), android.os.SystemClock.uptimeMillis() + 45_000);
            } catch (BridgeException e) {
                // Nothing goes down here.
            }
            assertEquals(shape, 0, s.scrolls);
        }
    }

    private static void hasNoList(String why, Node screen, String says) throws Exception {
        A11y a = new A11y();
        a.app("Chat", screen);
        try {
            JSONObject r = a.service.readList(new JSONObject("{}"), android.os.SystemClock.uptimeMillis() + 45_000);
            fail(why + r);
        } catch (BridgeException e) {
            assertEquals(why, "no_list", e.code);
            assertTrue(why + e.getMessage(), e.getMessage().contains(says));
        }
    }

    /** Bars of tabs, chips and small lists are not the list of a screen, and an empty one has no rows. */
    @Test
    public void aScreenWithoutAListSaysSo() throws Exception {
        String all = "is all there is";
        Node tabs = view("androidx.recyclerview.widget.RecyclerView", 0, 0, 320, 470).add(label("Home", 0, 0, 100, 40));
        tabs.info.setCollectionInfo(CollectionInfo.obtain(1, 3, false));
        hasNoList("columns", view("FrameLayout", 0, 0, 320, 470).add(tabs), all);
        Node rail = view("ListView", 0, 0, 80, 470).add(label("Home", 0, 0, 80, 40));
        hasNoList("a rail", view("FrameLayout", 0, 0, 320, 470).add(rail), all);
        Node text = view("ScrollView", 0, 0, 320, 470).add(label("Home", 0, 0, 80, 40));
        hasNoList("a text", view("FrameLayout", 0, 0, 320, 470).add(text), all);
        Node empty = view("androidx.recyclerview.widget.RecyclerView", 0, 0, 320, 470);
        hasNoList("empty", view("FrameLayout", 0, 0, 320, 470).add(empty), all);
    }

    /** With the keyboard over its window an app can be left without room for its list: nobody says then that there is none. */
    @Test
    public void aKeyboardMayHideTheList() throws Exception {
        Rect keys = new Rect(0, 230, 320, 470), top = new Rect(0, 0, 320, 230), low = new Rect(0, 234, 320, 470);
        for (Rect place : new Rect[] {null, top, low}) {
            A11y a = new A11y();
            a.window(AccessibilityWindowInfo.TYPE_INPUT_METHOD, "Keyboard", keys, null);
            Rect at = place == null ? new Rect(0, 0, 320, 470) : place;
            Node screen = view("FrameLayout", at.left, at.top, at.right, at.bottom).add(label("Search", 0, at.top, 320, at.top + 30));
            AccessibilityWindowInfo w = a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Contacts", at, screen);
            shadowOf(w).setActive(true);
            shadowOf(a.service).setRootInActiveWindow(screen.info);
            try {
                fail(String.valueOf(a.service.readList(new JSONObject("{}"), android.os.SystemClock.uptimeMillis() + 45_000)));
            } catch (BridgeException e) {
                assertEquals("no_list", e.code);
                assertEquals(e.getMessage(), place == top, e.getMessage().contains("is all there is"));
                assertEquals(place + ": " + e.extra, place != top, e.extra.optString("hint").contains("phone_global_action back"));
            }
        }
    }

    /** What a dialog keeps from scrolling goes on below: that is no list that fits. */
    @Test
    public void aLockedPageIsNoListThatFits() throws Exception {
        Node page = view("android.webkit.WebView", 0, 40, 320, 440), list = view("ListView", 0, 40, 320, 440);
        list.info.setCollectionInfo(CollectionInfo.obtain(20, 1, false));
        for (int i = 0; i < 20; i++) {
            Node row = label("Row " + i, 0, Math.min(440, 40 + i * 50), 320, Math.min(440, 90 + i * 50));
            row.info.setVisibleToUser(i < 8);
            row.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "listItem");
            list.add(row);
        }
        for (Node n : Arrays.asList(page, list)) n.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "list");
        hasNoList("locked", view("FrameLayout", 0, 0, 320, 470).add(page.add(list)), "dialog");
    }

    /** Two lists side by side: the one that scrolls is read, and the one that was asked for. */
    @Test
    public void theListOfAPaneIsRead() throws Exception {
        for (boolean asked : new boolean[] {false, true}) {
            Scroller mails = new Scroller(false, "androidx.recyclerview.widget.RecyclerView", contacts(14));
            mails.list.info.setCollectionInfo(CollectionInfo.obtain(14, 1, false));
            Node folders = view("ListView", 0, 40, 120, 440).id(APP + ":id/folders").add(label("Inbox", 0, 40, 120, 80), label("Sent", 0, 80, 120, 120));
            mails.shownIn(view("FrameLayout", 0, 0, 440, 470).add(folders, mails.list));
            JSONObject r = mails.read(asked ? "{\"within\":\"#folders\"}" : "{}");
            assertEquals(r.toString(), asked ? 2 : 14, r.getInt("count"));
            assertTrue(r.toString(), r.getBoolean("reached_end"));
            assertEquals(r.toString(), asked, mails.scrolls == 0);
        }
    }
}
