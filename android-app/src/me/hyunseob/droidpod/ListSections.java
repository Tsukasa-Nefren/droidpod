package me.hyunseob.droidpod;

import android.graphics.Rect;
import android.os.Bundle;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Tells a section of a list, such as a day of a chat, from a row. Both are
 * containers with labels in them. A section holds many views of one kind, one
 * below the other, each with labels of its own, and often only as wide as
 * what it says. The parts of a card or a post are few and differ: a header, a
 * text, a picture, a bar of buttons.
 *
 * <p>Once one section of a list was found, its sisters are opened too, however
 * few rows they have. What was opened once is opened on every screen.
 */
final class ListSections {
    /** So many rows make a section for certain. */
    private static final int SURE = 4;

    /** What was opened, see {@link #wrapper}. */
    private final Set<Object> opened = new HashSet<>();

    /** The large parts of a web page that had nothing to read in them when they were on the screen, each with what the page says before it. */
    final Map<AccessibilityNodeInfo, String> unread = new LinkedHashMap<>();
    /** The lists in a web page that scroll by themselves and had more than they showed. */
    final Map<AccessibilityNodeInfo, Inner> inner = new LinkedHashMap<>();
    /** The longest text of the last row on the last screen. */
    String lastSaid = "";
    /** Notes such a part. On the way up, what stands before the uppermost one comes into view only on the next screen. */
    void noteUnread(AccessibilityNodeInfo part, String after, boolean up) {
        // What it is in can have been opened since, and counts already.
        AccessibilityNodeInfo in = unread.isEmpty() ? null : Ask.parent(part);
        for (int i = 0; i < 5 && in != null; i++, in = Ask.parent(in)) if (unread.containsKey(in)) return;
        String was = unread.get(part);
        if (was == null || up && was.isEmpty()) unread.put(part, after);
    }

    /** A list in a web page that scrolls by itself. */
    static final class Inner {
        /** The first thing it says, and the selector to give as within for it, as JSON; or null where none names only it. */
        String text = "", within;
        /** It has rows above what it shows. */
        boolean midway;
    }

    /** The headings of the sections that were found, by what sisters have in common ({@link Child#kind}). */
    private final Map<Object, List<Object>> found = new HashMap<>();

    /** What a child of a list holds, as far as it is on screen. */
    static final class Child {
        /** The parent, and what else the sections of one list have in common. */
        private Object kind;
        /** Class and height of the label it starts with; null when it starts with something else, or its start is out of sight. */
        private Object heading;
        /** Its start is out of sight. */
        private boolean cut;
        /** Views of one class, one below the other, that hold labels. */
        private int rows;
        /** How many different widths those have. */
        private int widths;
        /** All that says something or can be pressed; and pictures, buttons and bars of buttons alone. */
        private int all, others;

        /** Whether it could be opened later, once a section was found; see {@link #isSister}. */
        boolean mayBeSection() {
            return rows > 0 || heading != null && all > 1;
        }
    }

    /** What was opened: the view, and the row it shows, as lists use a view again for another row. */
    static Object wrapper(AccessibilityNodeInfo n) {
        return Arrays.asList(n, placeOf(n));
    }

    /** Row and column of an item in its list, or null when the list does not tell. */
    static Object placeOf(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo.CollectionItemInfo at = n.getCollectionItemInfo();
        return at == null ? null : Arrays.asList(at.getRowIndex(), at.getColumnIndex());
    }

    /** The same with the row counted from the end of the list, which has so many. */
    static Object placeOf(AccessibilityNodeInfo n, int rows) {
        AccessibilityNodeInfo.CollectionItemInfo at = n.getCollectionItemInfo();
        return at == null || rows < 0 ? null : Arrays.asList(rows - at.getRowIndex(), at.getColumnIndex());
    }

    void open(AccessibilityNodeInfo n) {
        opened.add(wrapper(n));
    }

    boolean isOpened(AccessibilityNodeInfo n) {
        return opened.contains(wrapper(n));
    }

    /** Whether row, read as one on an earlier screen, is known to be a wrapper by now. */
    boolean opens(ListRow row) {
        return opened.contains(row.asWrapper) || row.asSection != null && isSister((Child) row.asSection);
    }

    /**
     * What each of kids holds; null for one that does something itself, and
     * for all of them when the parent is a list whose children are rows by
     * what it says. A web page may say that and have sections all the same.
     */
    static List<Child> look(AccessibilityNodeInfo parent, List<AccessibilityNodeInfo> kids, int top) {
        List<Child> out = new ArrayList<>();
        boolean rows = parent.getCollectionInfo() != null && !TouchPoint.ofChrome(parent);
        for (AccessibilityNodeInfo kid : kids) out.add(rows || kid.isClickable() ? null : look(parent, kid, top));
        return out;
    }

    private static Child look(AccessibilityNodeInfo parent, AccessibilityNodeInfo n, int top) {
        List<AccessibilityNodeInfo> kids = PhoneAccessibilityService.visibleChildren(n);
        if (kids.isEmpty()) return null;
        Child c = new Child();
        Rect b = new Rect();
        n.getBoundsInScreen(b);
        Bundle extras = n.getExtras();
        c.kind = Arrays.asList(parent, String.valueOf(n.getClassName()), String.valueOf(extras.get("AccessibilityNodeInfo.chromeRole")), b.left, b.right);
        c.cut = b.top <= top;
        Map<String, List<Rect>> holders = new HashMap<>();
        for (AccessibilityNodeInfo k : kids) {
            Rect kb = new Rect();
            k.getBoundsInScreen(kb);
            String cls = String.valueOf(k.getClassName());
            if (k.getChildCount() > 0 && PhoneAccessibilityService.hasOwnLabel(k, 0)) {
                holders.computeIfAbsent(cls, any -> new ArrayList<>()).add(kb);
            } else if (k.getChildCount() == 0 && !k.isClickable() && !cls.contains("Image")) {
                String[] said = PhoneAccessibilityService.shownText(k);
                if (said[0].isEmpty() && said[1].isEmpty()) continue; // a line between two rows
                if (c.all == 0 && !c.cut) c.heading = Arrays.asList(cls, kb.height());
            } else {
                c.others++;
            }
            c.all++;
        }
        for (List<Rect> of : holders.values()) {
            Set<Integer> widths = new HashSet<>();
            boolean below = true;
            for (int i = 0; i < of.size(); i++) {
                below &= i == 0 || of.get(i).top >= of.get(i - 1).bottom - 4;
                widths.add(of.get(i).width() / 8);
            }
            if (!below || of.size() <= c.rows) continue;
            c.rows = of.size();
            c.widths = widths.size();
        }
        return c;
    }

    /**
     * Whether c, a child of a list, is a section by itself.
     *
     * @param nearlyFull whether it takes up most of the list
     */
    boolean isSection(Child c, boolean nearlyFull) {
        // Rows as wide as what they say.
        boolean sure = c.rows >= SURE && c.widths >= 3 && c.others == 0;
        boolean most = nearlyFull && c.rows >= 3 && c.rows * 2 >= c.all;
        if (sure || most && c.rows >= SURE && c.rows * 5 >= c.all * 3) {
            List<Object> headings = found.computeIfAbsent(c.kind, any -> new ArrayList<>());
            if (!c.cut && !headings.contains(c.heading)) headings.add(c.heading);
        }
        return sure || most;
    }

    /** Whether c is one of the sections of which others were found: it starts with the same heading, or its start is out of sight. */
    boolean isSister(Child c) {
        List<Object> headings = found.get(c.kind);
        if (headings == null) return false;
        return c.cut || headings.isEmpty() ? c.rows > 0 : headings.contains(c.heading) && (c.heading != null || c.rows > 1);
    }
}
