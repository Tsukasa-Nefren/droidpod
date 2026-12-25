package me.hyunseob.droidpod;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.graphics.Rect;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.RealObject;
import org.robolectric.shadows.ShadowAccessibilityNodeInfo;
import org.robolectric.util.ReflectionHelpers;

/** A list shows other rows in the same views as it scrolls. A node_id then has to fail, not press another row. */
@RunWith(RobolectricTestRunner.class)
public class RecycledRowTest {
    private static final String PKG = "com.example.mail";
    private A11y a;
    private RpcDispatcher rpc;
    private Node badge, name, count, row, holder;
    private final List<String> clicked = new ArrayList<>();

    @Before public void setup() {
        TestApp.reset();
        A11y.reset();
        a = new A11y();
        PhoneAccessibilityService.instance = a.service;
        rpc = new RpcDispatcher(a.service);
    }

    private Node button(String what, Node n) {
        shadowOf(n.info).setOnPerformActionListener((action, args) -> {
            clicked.add(what);
            return true;
        });
        return n.click();
    }

    /** One row: a clickable view with a name, a count and a button that is called the same in every row. */
    private void show(boolean list) {
        badge = Node.of(PKG, "android.widget.TextView", 0, 60, 10, 90);
        name = Node.of(PKG, "android.widget.TextView", 10, 60, 200, 90).text("Alice");
        count = Node.of(PKG, "android.widget.TextView", 10, 90, 200, 110).text("2 new");
        row = button("row", Node.of(PKG, "android.view.ViewGroup", 0, 50, 320, 120).add(badge, name, count,
                button("more", Node.of(PKG, "android.widget.ImageButton", 270, 60, 310, 110).desc("More options"))));
        holder = Node.of(PKG, "androidx.recyclerview.widget.RecyclerView", 0, 50, 320, 470).add(row);
        if (list) {
            holder.scroll().info.setCollectionInfo(AccessibilityNodeInfo.CollectionInfo.obtain(9, 1, false));
        }
        a.clear().app("Mail", Node.of(PKG, "android.widget.FrameLayout", 0, 0, 320, 470).add(holder));
    }

    private JSONObject call(String action, JSONObject p) throws Exception {
        return rpc.dispatch(action, p, SystemClock.uptimeMillis() + 5000, "test", 0);
    }

    private int idOf(String line) throws Exception {
        return idIn(tree(), line);
    }

    private String tree() throws Exception {
        return call("get_tree", new JSONObject()).getJSONObject("screen").getString("tree");
    }

    private static int idIn(String tree, String line) {
        Matcher m = Pattern.compile("(?m)^\\[(\\d+)\\] " + line).matcher(tree);
        assertTrue(tree, m.find());
        return Integer.parseInt(m.group(1));
    }

    private String click(int id) throws Exception {
        JSONObject r = call("click", new JSONObject().put("node_id", id).put("return_tree", false));
        return r.optString("error_code", r.optString("outcome"));
    }

    @Test public void aRowThatShowsAnotherItemIsStale() throws Exception {
        for (boolean list : new boolean[] {true, false}) {
            show(list);
            int id = idOf("ViewGroup \"Alice");
            count.text("3 new"); // the same row, with news
            assertEquals("sent", click(id));
            badge.text("VIP");
            assertEquals("sent", click(id));
            name.text("Bob");
            assertEquals("list " + list, "stale_node", click(id));
        }
        assertEquals("[row, row, row, row]", clicked.toString());
    }

    /** Reading again keeps the ids of the tree before, but not without the same look at the row. */
    @Test public void anIdOfAnEarlierTreeIsCheckedTheSame() throws Exception {
        for (boolean list : new boolean[] {true, false}) {
            show(list);
            int id = idOf("ViewGroup \"Alice");
            tree();
            assertEquals("sent", click(id));
            assertEquals("that was an input", "stale_node", click(id));
            id = idOf("ViewGroup \"Alice");
            tree();
            name.text("Bob");
            assertEquals("list " + list, "stale_node", click(id));
        }
        assertEquals("[row, row]", clicked.toString());
    }

    /** What changes on its own is no name: 7 unread, then 8, or a clock. */
    @Test public void aRowOfNumbersKeepsItsId() throws Exception {
        show(true);
        name.text("10:41");
        count.text("7");
        int id = idOf("ViewGroup \"10:41");
        name.text("10:42");
        count.text("8");
        assertEquals("sent", click(id));
    }

    /** A node that can be read again, as on a phone: the plain fake keeps what it said when it was handed out. */
    @Implements(AccessibilityNodeInfo.class)
    public static class LiveNode extends ShadowAccessibilityNodeInfo {
        private static Node live;
        @RealObject private AccessibilityNodeInfo real;

        @Implementation protected boolean refresh() {
            Rect mine = new Rect(), its = new Rect();
            real.getBoundsInScreen(mine);
            if (live != null) live.info.getBoundsInScreen(its);
            if (live == null || !mine.equals(its)) return true;
            ReflectionHelpers.callInstanceMethod(real, "setSealed", ReflectionHelpers.ClassParameter.from(boolean.class, false));
            real.setText(live.info.getText());
            return true;
        }
    }

    /** The end of a long row is on the screen: its button, and what it says there, but not its first lines. */
    @Config(shadows = LiveNode.class)
    @Test public void aRowTooLongToReadKeepsItsId() throws Exception {
        for (boolean list : new boolean[] {true, false}) {
            show(list);
            Node text = Node.of(PKG, "android.view.ViewGroup", 0, 0, 320, 60);
            for (int i = 0; i < 90; i++) text.add(Node.of(PKG, "android.widget.TextView", 0, 0, 0, 0).text("Paragraph " + i).invisible());
            Node row = Node.of(PKG, "android.view.ViewGroup", 0, 0, 320, 120).add(text, name, count,
                    button("more", Node.of(PKG, "android.widget.ImageButton", 270, 60, 310, 110).desc("More options")));
            Node other = Node.of(PKG, "android.view.ViewGroup", 0, 120, 320, 240).add(
                    Node.of(PKG, "android.widget.TextView", 10, 130, 200, 160).text("Carl"),
                    Node.of(PKG, "android.widget.ImageButton", 270, 130, 310, 160).desc("More options").click());
            Node holder = Node.of(PKG, "androidx.recyclerview.widget.RecyclerView", 0, 0, 320, 470).add(row, other);
            holder.info.setCollectionInfo(AccessibilityNodeInfo.CollectionInfo.obtain(9, 1, false));
            a.clear().app("Mail", Node.of(PKG, "android.widget.FrameLayout", 0, 0, 320, 470).add(holder));
            LiveNode.live = name;
            int id = idOf("ImageButton desc=\"More options");
            // find reads all of the row, where the tree reads what is visible, and it is the same row.
            JSONObject find = new JSONObject().put("desc", "More options");
            assertEquals(id, call("find", find).getJSONArray("matches").getJSONObject(0).getInt("node_id"));
            assertEquals("sent", click(id));
            name.invisible(); // scrolled a little
            assertEquals("sent", click(id));
            count.text("3 new");
            assertEquals("the view with its name still says it", "sent", click(id));
            name.text("Bob");
            count.text("2 new");
            assertEquals("another part of it says the same", "stale_node", click(id));
        }
    }

    /** Ends in 9 s, then 8: the rest of the row says which one it is. */
    @Test public void aCountdownInTheNameKeepsItsId() throws Exception {
        for (boolean list : new boolean[] {true, false}) {
            show(list);
            name.text("Ends in 1 min 9 s");
            count.text("Lamp");
            Node other = Node.of(PKG, "android.view.ViewGroup", 0, 120, 320, 190).click().add(
                    Node.of(PKG, "android.widget.TextView", 10, 130, 200, 160).text("Ends in 5 min 3 s"));
            holder.add(other);
            int id = idOf("ViewGroup \"Ends in 1 min");
            name.text("Ends in 58 s");
            assertEquals("other words", "stale_node", click(id));
            name.text("Ends in 1 min 8 s");
            assertEquals("sent", click(idOf("ViewGroup \"Ends in 1 min")));
            id = idOf("ViewGroup \"Ends in 1 min");
            name.text("Ends in 1 min 7 s");
            assertEquals("list " + list, "sent", click(id));
            JSONObject find = new JSONObject().put("text", "Ends in 1 min 7 s");
            assertEquals("sent", click(call("find", find).getJSONArray("matches").getJSONObject(0).getInt("node_id")));
            other.add(Node.of(PKG, "android.widget.TextView", 10, 160, 200, 190).text("Lamp"));
            name.text("Ends in 1 min 6 s");
            assertEquals("every row says that", "stale_node", click(id));
        }
    }

    private Node other(String title, String text) {
        Node other = Node.of(PKG, "android.view.ViewGroup", 0, 120, 320, 190).add(
                Node.of(PKG, "android.widget.TextView", 10, 130, 200, 150).text(title),
                Node.of(PKG, "android.widget.TextView", 10, 150, 200, 170).text(text),
                Node.of(PKG, "android.widget.ImageButton", 270, 130, 310, 160).desc("More options").click());
        holder.add(other);
        return other;
    }

    /** Order 1001 was taken away, and its views show order 1002: in digits alone, that is a countdown. */
    @Test public void theNextOrderInTheSameViewsIsAnotherRow() throws Exception {
        String[][] orders = {
            {"", "Anna, Main Street", "", "Ben, Park Road"}, // and no other row says "More options" once it is alone
            {"1.", "Anna, Main Street", "1.", "Ben, Park Road"}, // the number of a list says nothing
            {"Paid", "Table 4", "Paid", "Table 7"}, // a status only some rows share
        };
        for (String[] o : orders) {
            show(true);
            badge.text(o[0]);
            name.text("Order 1001");
            count.text(o[1]);
            if (o[0].equals("Paid")) {
                badge.text("");
                row.add(Node.of(PKG, "android.widget.TextView", 200, 90, 260, 110).text("Paid"));
            }
            Node second = other("Order 1002", o[3]);
            int id = idOf("ImageButton desc=\"More options");
            assertEquals("sent", click(id));
            name.text("Order 1002");
            count.text(o[3]);
            second.invisible();
            assertEquals(String.join(" ", o), "stale_node", click(id));
        }
        assertEquals("[more, more, more]", clicked.toString());
    }

    /** "1 in your cart" and a button: nothing but the number changes, and it is the same card. */
    @Test public void aCounterWithAButtonKeepsItsId() throws Exception {
        show(true);
        name.text("1 in your cart");
        count.text("");
        int id = idOf("ImageButton desc=\"More options");
        for (int i = 2; i < 5; i++) {
            assertEquals("sent", click(id));
            name.text(i + " in your cart");
        }
    }

    /** Room 101 and room 102 are both free, and only the number says which is which. */
    @Test public void anotherNumberInAnotherPlaceIsAnotherRow() throws Exception {
        show(true);
        name.text("Room 101");
        count.text("free");
        row.info.setCollectionItemInfo(AccessibilityNodeInfo.CollectionItemInfo.obtain(1, 1, 0, 1, false));
        int id = idOf("ImageButton desc=\"More options");
        name.text("Room 102");
        assertEquals("sent", click(id));
        row.info.setCollectionItemInfo(AccessibilityNodeInfo.CollectionItemInfo.obtain(2, 1, 0, 1, false));
        assertEquals("stale_node", click(id));
    }

    /** A list of rows, each with these texts one below the other, a button at the end and a number in the list. */
    private Node[] rows(int height, String[]... texts) {
        Node list = Node.of(PKG, "androidx.recyclerview.widget.RecyclerView", 0, 0, 320, 470);
        list.info.setCollectionInfo(AccessibilityNodeInfo.CollectionInfo.obtain(9, 1, false));
        Node[] rows = new Node[texts.length];
        for (int r = 0; r < rows.length; r++) {
            int top = r * height;
            rows[r] = button("row " + r, Node.of(PKG, "android.view.ViewGroup", 0, top, 320, top + height));
            for (int i = 0; i < texts[r].length; i++) {
                rows[r].add(Node.of(PKG, "android.widget.TextView", 10, top + i * 10, 200, top + i * 10 + 10).text(texts[r][i]));
            }
            rows[r].add(button("more " + r, Node.of(PKG, "android.widget.ImageButton", 270, top, 310, top + 40).desc("More options")));
            rows[r].info.setCollectionItemInfo(AccessibilityNodeInfo.CollectionItemInfo.obtain(r, 1, 0, 1, false));
            list.add(rows[r]);
        }
        a.clear().app("Mail", Node.of(PKG, "android.widget.FrameLayout", 0, 0, 320, 470).add(list));
        return rows;
    }

    private static void say(Node row, String... texts) {
        for (int i = 0; i < texts.length; i++) row.kids().get(i).text(texts[i]);
    }

    /** The ids of the first row's button and of the row, from the tree or from find. */
    private int[] firstRow(boolean find, String word) throws Exception {
        String tree = tree();
        // A row of many labels has no line of its own.
        if (!find) return new int[] {idIn(tree, "ImageButton desc=\"More options"), tree.contains("] ViewGroup ") ? idIn(tree, "ViewGroup ") : -1};
        JSONObject more = new JSONObject().put("desc", "More options");
        return new int[] {call("find", more).getJSONArray("matches").getJSONObject(0).getInt("node_id"),
                call("find", new JSONObject().put("text", word)).getJSONArray("matches").getJSONObject(0).getInt("node_id")};
    }

    /** Every row begins with the same icon or status: that names none of them. */
    @Test public void whatAllRowsBeginWithIsNoName() throws Exception {
        for (boolean find : new boolean[] {false, true}) {
            String[][] folders = {{"Folder", "DCIM", "12 items"}, {"Folder", "Download", "3 items"}, {"Folder", "Music", "40 items"}};
            Node[] rows = rows(100, folders);
            int[] ids = firstRow(find, "DCIM");
            say(rows[0], "Folder", "DCIM", "13 items");
            assertEquals("sent", click(ids[0]));
            assertEquals("sent", click(ids[1]));
            say(rows[0], "Folder", "Android", "1 item");
            assertEquals("stale_node", click(ids[0]));
            assertEquals("stale_node", click(ids[1]));
            assertEquals("[more 0, row 0]", clicked.toString());
            clicked.clear();
        }
    }

    /** Where every text is in another row as well, only all of them together tell a row. */
    @Test public void aRowThatSaysNothingOfItsOwnIsToldByAllItSays() throws Exception {
        Node[] rows = rows(100, new String[] {"Paid", "Table 4", "Anna"}, new String[] {"Paid", "Table 4", "Ben"},
                new String[] {"Open", "Table 7", "Anna"});
        int[] ids = firstRow(false, "");
        rows[0].kids().get(3).state("on");
        assertEquals("sent", click(ids[0]));
        say(rows[0], "Paid", "Table 7", "Cem");
        assertEquals("stale_node", click(ids[0]));
        assertEquals("stale_node", click(ids[1]));
    }

    /** "Sale" in front of a countdown in every row: the one that ticks is still the same. */
    @Test public void aCountdownBehindASharedWordKeepsItsId() throws Exception {
        for (boolean find : new boolean[] {false, true}) {
            Node[] rows = rows(100, new String[] {"Sale", "Ends in 1 min 9 s", "Lamp"}, new String[] {"Sale", "Ends in 5 min 3 s", "Chair"});
            int[] ids = firstRow(find, "Ends in 1 min 9 s");
            say(rows[0], "Sale", "Ends in 1 min 8 s", "Lamp");
            assertEquals("sent", click(ids[0]));
            say(rows[0], "Sale", "Ends in 1 min 8 s", "Table");
            assertEquals("stale_node", click(ids[0]));
        }
    }

    /** Counts how many times the children of one node are asked for. */
    @Implements(AccessibilityNodeInfo.class)
    public static class Counted extends ShadowAccessibilityNodeInfo {
        private static AccessibilityNodeInfo of;
        private static int reads;
        @RealObject private AccessibilityNodeInfo real;

        @Implementation protected AccessibilityNodeInfo getChild(int index) {
            if (real.equals(of)) reads++;
            return super.getChild(index);
        }
    }

    private int readsIn(String action, String params) throws Exception {
        Counted.reads = 0;
        JSONObject r = call(action, new JSONObject(params).put("return_tree", false));
        assertEquals(r.toString(), params.contains("DCIM"), r.has("match"));
        if (r.has("match")) assertTrue(r.toString(), r.getJSONObject("match").getInt("node_id") > 0);
        return Counted.reads;
    }

    /** A row that a wait or a scroll names has its id from the tree taken then: no other row is read again for it. */
    @Config(shadows = Counted.class)
    @Test public void aRowWithAnIdIsNotToldFromTheOthersAgain() throws Exception {
        Node[] rows = rows(100, new String[] {"Folder", "DCIM"}, new String[] {"Folder", "Download"}, new String[] {"Folder", "Music"});
        Counted.of = rows[2].info;
        Counted.reads = 0;
        tree();
        int tree = Counted.reads;
        // One that finds nothing looks a second time, for what is off the screen, and a third, for a web page that is still empty.
        int search = readsIn("wait", "{\"text\":\"nowhere\",\"timeout_ms\":0}") / 3;
        assertTrue(tree > 0 && search > 0);
        assertEquals(search + tree, readsIn("wait", "{\"text\":\"DCIM\"}"));
        // A scroll looks for its list as well.
        assertEquals(2 * search + tree, readsIn("scroll", "{\"until_text\":\"DCIM\"}"));
    }

    /** A shop card with more labels than a row usually has, but room in the list for others: no page. */
    @Test public void aCardWithManyLabelsIsARow() throws Exception {
        String[] lamp = {"Lamp", "19 EUR", "4.5 of 5", "Free delivery", "In stock", "Warm light", "LED", "2 m cable",
                "Black", "Sold by Anna", "Returns within 30 days"};
        String[] chair = {"Chair", "89 EUR", "4.1 of 5", "Delivery 5 EUR", "3 left", "Oak", "Foldable", "45 cm high",
                "Brown", "Sold by Ben", "Returns within 14 days"};
        for (boolean find : new boolean[] {false, true}) {
            Node[] rows = rows(376, lamp); // 80% of the list
            int[] ids = firstRow(find, "Lamp");
            rows[0].kids().get(4).text("Last one");
            assertEquals("sent", click(ids[0]));
            say(rows[0], chair);
            assertEquals("stale_node", click(ids[0]));
        }
    }

    /** A list, or one inside a row, shows other content as it scrolls and is still the same list. */
    @Test public void aListKeepsItsId() throws Exception {
        for (boolean inRow : new boolean[] {false, true}) {
            Node first = Node.of(PKG, "android.widget.TextView", 10, 60, 100, 110).text("Alice");
            Node strip = Node.of(PKG, "android.widget.HorizontalScrollView", 0, 50, 320, 120).scroll().click().add(first);
            Node open = button("open", Node.of(PKG, "android.widget.ImageButton", 270, 130, 310, 160));
            Node row = Node.of(PKG, "android.view.ViewGroup", 0, 50, 320, 170).add(strip, open);
            Node list = Node.of(PKG, "androidx.recyclerview.widget.RecyclerView", 0, 50, 320, 470).scroll().add(row);
            list.info.setCollectionInfo(AccessibilityNodeInfo.CollectionInfo.obtain(9, 1, false));
            a.clear().app("Mail", Node.of(PKG, "android.widget.FrameLayout", 0, 0, 320, 470).add(list));
            shadowOf(strip.info).setOnPerformActionListener((action, args) -> true);
            String tree = tree();
            first.text("Bob");
            assertEquals("sent", click(idIn(tree, "ImageButton")));
            if (inRow) {
                assertEquals("sent", click(idIn(tree, "HorizontalScrollView")));
                continue;
            }
            JSONObject r = call("scroll", new JSONObject().put("node_id", idIn(tree, "RecyclerView")).put("return_tree", false));
            assertNotEquals(r.toString(), "stale_node", r.optString("error_code"));
        }
    }

    /** A page of a pager is an item of a list as well, but its first text says nothing about its buttons. */
    @Test public void aPageIsNoRow() throws Exception {
        Node title = Node.of(PKG, "android.widget.TextView", 0, 50, 320, 70).text("Loading");
        Node page = Node.of(PKG, "android.widget.FrameLayout", 0, 50, 320, 470).add(title);
        for (int i = 0; i < 12; i++) page.add(Node.of(PKG, "android.widget.TextView", 0, 80 + i * 20, 200, 98 + i * 20).text("Line " + i));
        page.add(button("save", Node.of(PKG, "android.widget.Button", 200, 400, 320, 460).text("Save")));
        Node pager = Node.of(PKG, "androidx.viewpager2.widget.ViewPager2", 0, 50, 320, 470).add(page);
        pager.info.setCollectionInfo(AccessibilityNodeInfo.CollectionInfo.obtain(1, 3, false));
        a.clear().app("Mail", Node.of(PKG, "android.widget.FrameLayout", 0, 0, 320, 470).add(pager));
        int id = idOf("Button \"Save");
        title.text("Ready");
        assertEquals("sent", click(id));
    }

    @Test public void soIsAButtonInItWhoseNameStaysTheSame() throws Exception {
        show(true);
        int id = idOf("ImageButton desc=\"More options");
        assertEquals("sent", click(id));
        name.text("Bob");
        assertEquals("stale_node", click(id));
        assertEquals("[more]", clicked.toString());
    }

    /** find hands out the ids of the tree again while a node is the same, and a new one once its row is another. */
    @Test public void findGivesTheButtonOfAnotherRowAnotherId() throws Exception {
        show(true);
        JSONObject find = new JSONObject().put("desc", "More options");
        int id = call("find", find).getJSONArray("matches").getJSONObject(0).getInt("node_id");
        assertEquals(id, call("find", find).getJSONArray("matches").getJSONObject(0).getInt("node_id"));
        name.text("Bob");
        int now = call("find", find).getJSONArray("matches").getJSONObject(0).getInt("node_id");
        assertNotEquals(id, now);
        assertEquals("stale_node", click(id));
        assertEquals("sent", click(now));
    }
}
