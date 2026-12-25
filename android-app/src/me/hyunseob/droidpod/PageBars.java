package me.hyunseob.droidpod;

import android.graphics.Rect;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.ArrayList;
import java.util.List;

/**
 * The bars that a web page keeps at the top and bottom of its view while the
 * rest scrolls under them: a title, a row of filters, a button to buy. The
 * browser counts what lies under them as visible, and nothing in its tree says
 * that a node is fixed. So they are told by a scroll: they are what stayed.
 */
final class PageBars {
    /** So many looks at nodes; each is a call into the browser. */
    private static final int MAX_READS = 40;
    private static final int SLACK = 4;
    private static final long BACK_MS = 300;
    /** Pages whose bars are kept for the next call. */
    private static final int KEPT = 4;
    private static final List<PageBars> known = new ArrayList<>();

    private final AccessibilityNodeInfo page;
    private final Rect view = new Rect();
    /** Next to each other from the edge on, with no more than this between them. */
    private final int gap;
    private final List<AccessibilityNodeInfo> nodes = new ArrayList<>();
    private final List<int[]> places = new ArrayList<>();
    private final List<AccessibilityNodeInfo> bars = new ArrayList<>();
    /** Between them things are in full view. */
    int top, bottom;

    PageBars(AccessibilityNodeInfo page) {
        this.page = page;
        page.getBoundsInScreen(view);
        top = view.top;
        bottom = view.bottom;
        gap = Math.round(12 * android.content.res.Resources.getSystem().getDisplayMetrics().density);
    }

    /** Something visible on the page before it scrolls. What is higher than a third of the view is no bar. */
    void add(AccessibilityNodeInfo n) {
        int[] at = place(n);
        if (Math.min(at[1], view.bottom) - Math.max(at[0], view.top) > view.height() / 3) return;
        nodes.add(n);
        places.add(at);
    }

    /** Top and bottom of a node, also where it is out of view, and what is in view of its left and right. */
    static int[] place(AccessibilityNodeInfo n) {
        Rect b = new Rect();
        n.getBoundsInScreen(b);
        return new int[] {n.getExtras().getInt(WebScroll.TOP, b.top), n.getExtras().getInt(WebScroll.BOTTOM, b.bottom), b.left, b.right};
    }

    /**
     * Waits until the bars that page had are back in their place. For a moment after a scroll the browser tells the
     * new places of what moved and those of the bars as if they had moved along.
     */
    static void await(AccessibilityNodeInfo page) {
        PageBars bars = kept(page);
        if (bars == null) return;
        for (long until = SystemClock.uptimeMillis() + BACK_MS; !bars.stay(); SystemClock.sleep(30)) {
            if (SystemClock.uptimeMillis() < until) continue;
            synchronized (known) {
                known.remove(bars);
            }
            return;
        }
    }

    /** To be asked for once the page has moved. */
    void look() {
        await(page);
        top = edge(true);
        bottom = edge(false);
        if (bottom - top < view.height() / 3) {
            // Whatever this is, it is no page with bars.
            top = view.top;
            bottom = view.bottom;
            bars.clear();
        }
        synchronized (known) {
            known.removeIf(b -> b.page.equals(page));
            if (known.size() == KEPT) known.remove(0);
            known.add(this);
        }
    }

    private int edge(boolean start) {
        int edge = start ? view.top : view.bottom, reads = 0;
        List<Integer> seen = new ArrayList<>();
        while (true) {
            int to = edge, left = view.right, right = view.left;
            List<AccessibilityNodeInfo> stay = new ArrayList<>();
            for (int i = 0; i < nodes.size() && reads < MAX_READS; i++) {
                int[] at = places.get(i);
                int from = start ? at[0] - edge : edge - at[1], up = start ? at[1] : at[0];
                if (from > gap || (start ? up <= edge : up >= edge) || seen.contains(i)) continue;
                seen.add(i);
                reads++;
                if (!stays(nodes.get(i), at)) continue;
                stay.add(nodes.get(i));
                to = start ? Math.max(to, up) : Math.min(to, up);
                left = Math.min(left, at[2]);
                right = Math.max(right, at[3]);
            }
            // A round button or a menu at the side leaves the rows beside it in view.
            if (right - left < view.width() / 2) return edge;
            bars.addAll(stay);
            edge = to;
        }
    }

    /**
     * Which way to scroll for more of n, or of the row it is in, that is there but lies under a bar or beyond the edge.
     *
     * @return "up", "down", or null when enough of it is in view, or nothing
     */
    static String hides(AccessibilityNodeInfo n, AccessibilityNodeInfo page) {
        if (!TouchPoint.ofChrome(n) || !TouchPoint.ofChrome(page) || Visibility.isOffscreen(n)) return null;
        PageBars bars = of(page);
        if (bars == null) bars = new PageBars(page);
        int[] own = place(n), row = own;
        int free = bars.bottom - bars.top;
        AccessibilityNodeInfo up = Ask.parent(n);
        for (int i = 0; ; i++, up = Ask.parent(up)) {
            if (up == null) return null; // in another list
            if (up.equals(page)) break;
            int[] at = place(up);
            // What hangs out of a section is no part of a row.
            if (i < 4 && at[1] - at[0] <= free / 3 && own[0] < at[1] && own[1] > at[0]) row = at;
        }
        // In view, and yet outside of the list it is in: it is fixed over the page.
        if (own[1] <= bars.view.top || own[0] >= bars.view.bottom) return null;
        if (bars.bars.contains(n) || own[1] - own[0] > free) return null;
        boolean whole = own[0] >= bars.top - SLACK && own[1] <= bars.bottom + SLACK;
        int shown = Math.min(row[1], bars.bottom) - Math.max(row[0], bars.top);
        if (whole && shown * 2 >= row[1] - row[0]) return null;
        return row[0] < bars.top ? "up" : "down";
    }

    /** Whether things that way lie under a bar that is known, and are not just cut off by the edge. */
    static boolean hasBar(AccessibilityNodeInfo page, String way) {
        PageBars bars = of(page);
        return bars != null && ("up".equals(way) ? bars.top > bars.view.top : bars.bottom < bars.view.bottom);
    }

    static boolean stays(AccessibilityNodeInfo n, int[] was) {
        if (!Ask.refresh(n)) return false;
        int[] now = place(n);
        return Math.abs(now[0] - was[0]) <= SLACK && Math.abs(now[1] - was[1]) <= SLACK;
    }

    /** What the last scroll of page showed of its bars, unless they have changed since; or null. */
    static PageBars of(AccessibilityNodeInfo page) {
        PageBars bars = kept(page);
        return bars != null && bars.stay() ? bars : null;
    }

    private static PageBars kept(AccessibilityNodeInfo page) {
        Rect now = new Rect();
        page.getBoundsInScreen(now);
        synchronized (known) {
            for (PageBars b : known) if (b.page.equals(page) && b.view.equals(now)) return b;
        }
        return null;
    }

    private boolean stay() {
        for (AccessibilityNodeInfo n : bars) if (!stays(n, places.get(nodes.indexOf(n)))) return false;
        return true;
    }
}
