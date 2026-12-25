package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction;
import android.view.accessibility.AccessibilityWindowInfo;
import java.time.Duration;
import java.util.ArrayList;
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

/** Lists inside a web page with a bar above them: Chromium gives what they hide its real place, and marks it. */
@RunWith(RobolectricTestRunner.class)
public class RowOrderTest {
    private static final String APP = "com.example.browser";
    private static final int TOP = 140, BOTTOM = 440, WINDOW = 470;
    private Thread ticker;
    private volatile boolean ticking;

    @Before public void freshInstall() {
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

    @After public void stopTicker() throws Exception {
        ticking = false;
        ticker.join(1000);
    }

    private static Node label(String s, int l, int t, int r, int b) {
        return Node.of(APP, "android.view.View", l, t, r, b).text(s);
    }

    private static final class Inner {
        final A11y a = new A11y();
        final Node list = Node.of(APP, "android.widget.GridView", 0, TOP, 320, BOTTOM);
        final Map<Node, Rect> at = new IdentityHashMap<>();
        final Map<Node, Integer> sticky = new IdentityHashMap<>();
        final Node[] rows;
        int height, offset, bar;

        Inner(Node... rows) {
            this.rows = rows;
            for (Node n : rows) {
                Rect b = new Rect();
                n.info.getBoundsInScreen(b);
                at.put(n, b);
                height = Math.max(height, b.bottom);
                n.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "row");
            }
            list.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "grid");
            list.add(rows);
            shadowOf(list.info).setOnPerformActionListener((action, args) -> {
                int by = (int) ((BOTTOM - TOP) * 0.75);
                standAt(Math.max(0, Math.min(height - (BOTTOM - TOP), offset + (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD ? by : -by))));
                return true;
            });
        }

        void standAt(int y) {
            offset = y;
            boolean more = height > BOTTOM - TOP;
            list.info.setScrollable(more);
            offer(more && y < height - (BOTTOM - TOP), AccessibilityAction.ACTION_SCROLL_FORWARD);
            offer(more && y > 0, AccessibilityAction.ACTION_SCROLL_BACKWARD);
            for (Node n : rows) {
                Rect b = new Rect(at.get(n));
                if (sticky.containsKey(n)) b.offsetTo(b.left, Math.max(b.top, Math.min(offset + bar, sticky.get(n) - b.height())));
                b.offset(0, TOP - offset);
                int top = Math.max(0, Math.min(WINDOW, b.top)), bottom = Math.max(0, Math.min(WINDOW, b.bottom));
                n.info.setBoundsInScreen(new Rect(b.left, top, b.right, bottom));
                n.info.setVisibleToUser(bottom > top);
                if (top > b.top) n.info.getExtras().putInt("AccessibilityNodeInfo.unclippedTop", b.top); else n.info.getExtras().remove("AccessibilityNodeInfo.unclippedTop");
                if (bottom < b.bottom) n.info.getExtras().putInt("AccessibilityNodeInfo.unclippedBottom", b.bottom); else n.info.getExtras().remove("AccessibilityNodeInfo.unclippedBottom");
                n.info.getExtras().putBoolean("AccessibilityNodeInfo.offscreen", b.bottom <= TOP || b.top >= BOTTOM);
            }
        }

        private void offer(boolean yes, AccessibilityAction action) {
            list.info.removeAction(action);
            if (yes) list.info.addAction(action);
        }

        List<String> read(String dir, String more) throws Exception {
            standAt(dir.equals("down") ? 0 : height - (BOTTOM - TOP));
            a.app("Page", Node.of(APP, "android.widget.FrameLayout", 0, 0, 320, WINDOW).add(list));
            JSONObject r = a.service.readList(new JSONObject("{\"max_scrolls\":30,\"direction\":\"" + dir + "\"" + more + "}"), android.os.SystemClock.uptimeMillis() + 45_000);
            List<String> out = new ArrayList<>();
            JSONArray items = r.getJSONArray("items");
            for (int i = 0; i < items.length(); i++) out.add((items.getJSONObject(i).has("group") ? items.getJSONObject(i).getString("group") + "/" : "") + items.getJSONObject(i).getString("text"));
            return out;
        }
    }

    /** A heading that sticks below a bar of bar pixels which is fixed over the scrolling page, or to the edge itself. */
    private static String sticky(int bar, int caption, int gap, int card, String dir, String more) throws Exception {
        List<String> want = new ArrayList<>();
        List<Node> rows = new ArrayList<>();
        Map<Node, Integer> dates = new IdentityHashMap<>();
        int y = bar;
        for (int d = 0; d < 3; d++) {
            Node date = label("Day " + d, 0, y, 320, y + caption);
            rows.add(date);
            want.add("Day " + d);
            y += caption;
            for (int i = 0; i < 9; i++, y += card + gap) {
                rows.add(label("Post " + d + i, 0, y, 320, y + card));
                want.add("Post " + d + i);
            }
            dates.put(date, y);
        }
        Inner in = new Inner(rows.toArray(new Node[0]));
        in.bar = bar;
        in.sticky.putAll(dates);
        List<String> got = in.read(dir, more);
        return want.equals(got) ? "" : got.toString();
    }

    @Test public void aHeadingBelowABarKeepsItsPlace() throws Exception {
        for (int bar : new int[] {0, 56, 70}) for (int card : new int[] {40, 90}) for (String dir : new String[] {"down", "up"}) {
            assertEquals("bar " + bar + " card " + card + " " + dir, "", sticky(bar, 20, 16, card, dir, "") + sticky(bar, 28, 32, card, dir, ""));
        }
    }

    /** Rows of unequal height, reused, with some beyond both edges; and in the order of the page. */
    @Test public void aTableWithRowsBeyondItsEdges() throws Exception {
        for (String dir : new String[] {"down", "up"}) {
            for (int step : new int[] {1, 7, 11}) {
                List<String> want = new ArrayList<>();
                Node[] rows = new Node[40];
                int y = 0;
                for (int i = 0; i < rows.length; i++) {
                    int h = 24 + i * 13 % 40;
                    want.add("Row " + i);
                    rows[i * step % rows.length] = label("Row " + i, 0, y, 320, y + h + 1);
                    y += h;
                }
                assertEquals(dir + " " + step, want, new Inner(rows).read(dir, ""));
            }
        }
    }

    /** Two columns, row by row, with cells of unequal height that stand on one base line; and column by column. */
    @Test public void aGridStaysInTheOrderOfThePage() throws Exception {
        for (boolean byRow : new boolean[] {true, false}) {
            List<String> want = new ArrayList<>();
            List<Node> cells = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                int col = byRow ? i % 2 : i / 5, line = byRow ? i / 2 : i % 5, less = i * 5 % 17;
                want.add("Cell " + i);
                cells.add(label("Cell " + i, col * 160, line * 60 + less, col * 160 + 150, line * 60 + 60));
            }
            assertEquals("by row " + byRow, want, new Inner(cells.toArray(new Node[0])).read("down", ""));
        }
    }

    /** Dates that stick to the top, and rows without a gap below them. */
    @Test public void aStickyHeadingKeepsItsPlace() throws Exception {
        StringBuilder wrong = new StringBuilder();
        for (int gap : new int[] {0, 8, 16, 22, 24, 28, 32, 40}) {
            for (String dir : new String[] {"down", "up"}) {
                List<String> want = new ArrayList<>();
                List<Node> rows = new ArrayList<>();
                Map<Node, Integer> dates = new IdentityHashMap<>();
                int y = 0;
                for (int d = 0; d < 3; d++) {
                    Node date = label("Day " + d, 0, y, 320, y + 28);
                    rows.add(date);
                    want.add("Day " + d);
                    y += 28;
                    for (int i = 0; i < 9; i++, y += 40 + gap) {
                        rows.add(label("Post " + d + i, 0, y, 320, y + 40));
                        want.add("Post " + d + i);
                    }
                    dates.put(date, y);
                }
                Inner in = new Inner(rows.toArray(new Node[0]));
                in.sticky.putAll(dates);
                List<String> got = in.read(dir, "");
                if (!want.equals(got)) wrong.append("\n").append(dir).append(" gap ").append(gap).append(": ").append(got);
            }
        }
        assertEquals("", wrong.toString());
    }
}
