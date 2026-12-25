package me.hyunseob.droidpod;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.List;

/**
 * Where a walk over accessibility nodes goes on below a node that says it is
 * not visible, and which part of a node in a web page shows. Every walk that
 * looks for what is on screen asks here.
 *
 * <p>A node is on screen by its own isVisibleToUser(), not by its parent's. A
 * View works that flag out from everything around it (the visibility, alpha
 * and clipping of each ancestor), so a visible View inside an invisible one
 * really is on screen. That is how every Compose screen with a View in it
 * looks to an accessibility service: Compose marks the holder of an
 * AndroidView as not visible, to keep TalkBack from focusing the holder, and
 * everything inside it as it is. The holder's class name is no help, because
 * release builds rename it.
 */
final class Visibility {
    private Visibility() {
    }

    private static final String WEB_VIEW = "android.webkit.WebView";
    private static final String COMPOSE_VIEW = "androidx.compose.ui.platform.ComposeView";
    /** Compose 1.5 and later offers this with every node of its own; a View never does. */
    private static final String COMPOSE_NODE = "androidx.compose.ui.semantics.id";
    private static final String OFFSCREEN = "AccessibilityNodeInfo.offscreen";
    /** With less than this left, a node that is cut off is not touched. */
    static final int MIN_FREE = 16;

    /**
     * Whether a scrolling area, a dialog or a closed section of a web page hides all of node. Chromium calls it
     * visible all the same, with bounds where other things are, and marks it with this.
     */
    static boolean isOffscreen(AccessibilityNodeInfo node) {
        return node.getExtras().getBoolean(OFFSCREEN);
    }

    /**
     * Cuts b, the bounds of a node in a web page, to what the scrolling areas and dialogs around it leave of it, as
     * Android does itself for Views. A bar or menu fixed on the screen shares nothing with them and stays as it is.
     *
     * @return whether enough of it is left for a touch
     */
    static boolean clip(AccessibilityNodeInfo node, Rect b) {
        if (isOffscreen(node)) return false;
        if (!TouchPoint.ofChrome(node)) return true;
        int w = Math.min(b.width(), MIN_FREE), h = Math.min(b.height(), MIN_FREE);
        Rect area = new Rect();
        AccessibilityNodeInfo up = Ask.parent(node);
        for (int i = 0; i < 64 && up != null && TouchPoint.ofChrome(up); i++, up = Ask.parent(up)) {
            if (!clips(up)) continue;
            up.getBoundsInScreen(area);
            b.intersect(area);
        }
        return b.width() >= w && b.height() >= h;
    }

    /** Whether what scrolls around node, a part of a web page, leaves nothing of it, whatever it is that hides it. */
    static boolean isCutOff(AccessibilityNodeInfo node) {
        Rect b = new Rect(), area = new Rect();
        node.getBoundsInScreen(b);
        AccessibilityNodeInfo up = Ask.parent(node);
        for (int i = 0; i < 64 && !b.isEmpty() && up != null && TouchPoint.ofChrome(up); i++, up = Ask.parent(up)) {
            if (!clips(up)) continue;
            up.getBoundsInScreen(area);
            if (!b.intersect(area)) return true;
        }
        return b.isEmpty();
    }

    /**
     * The same on the way down a tree.
     *
     * @param area what the last call gave for the parent of node, or null
     * @return the area for what is in node
     */
    static Rect clip(AccessibilityNodeInfo node, Rect b, Rect area) {
        if (area != null) b.intersect(area);
        return clips(node) && TouchPoint.ofChrome(node) ? new Rect(b) : area;
    }

    /**
     * Which child of a long page or list is the first that is not above the view, or one near it. The children follow
     * each other, so it is found by halving. Where they do not, this is any of them: only for what needs no more.
     */
    static int firstInView(AccessibilityNodeInfo node) {
        Rect b = new Rect();
        node.getBoundsInScreen(b);
        int top = Math.max(0, b.top), from = 0, to = node.getChildCount();
        while (from < to) {
            int mid = (from + to) >>> 1;
            AccessibilityNodeInfo c = Ask.child(node, mid);
            if (c != null) c.getBoundsInScreen(b);
            // A web page has them on its edge, with no height.
            if (c != null && !c.isVisibleToUser() && b.bottom <= top) from = mid + 1;
            else to = mid;
        }
        return Math.min(from, node.getChildCount() - 1);
    }

    private static boolean clips(AccessibilityNodeInfo node) {
        return node.isScrollable() || String.valueOf(node.getClassName()).endsWith("Dialog");
    }

    /**
     * Whether to look below node, a child of parent that is not visible itself.
     * Two kinds of node stay closed:
     * <ul>
     * <li>One with no part of it on the screen: scrolled away, collapsed or
     *     clipped off. A long web page has thousands of them, and reading
     *     them all would use up the time meant for what is on screen. Only a
     *     frame that the page runs out of ({@link #runsOut}) is looked into,
     *     a section that something hangs out of ({@link #holdsFloat}), and a
     *     box with a bar in it that stays on the screen ({@link #holdsFixed}).
     * <li>One that hosts content not made of Views, a web page or Compose, or
     *     that is a node of Compose itself. What is in it does not know that
     *     it is transparent and goes on saying that it is visible.
     * </ul>
     *
     * @param at which child of parent node is
     * @param looks the {@link #looks} of the walk that asks
     */
    static boolean opens(AccessibilityNodeInfo parent, int at, AccessibilityNodeInfo node, Looks looks) {
        if (node.getChildCount() == 0) return false;
        Rect b = new Rect();
        node.getBoundsInScreen(b);
        if (b.isEmpty()) {
            return looks.holders.contains(node) || isAbove(node, b) && (runsOut(node, looks) || holdsFloat(node, b, looks))
                    || (at < FIRST_BOXES || at >= parent.getChildCount() - LAST_BOXES) && holdsFixed(node, b, looks);
        }
        // A page's own root, right inside the WebView, has the same class name but is not the host.
        if (is(node, WEB_VIEW)) return is(parent, WEB_VIEW);
        // The name is for apps with an older Compose. It is the real class name before Compose 1.13,
        // so a release build can change it, and a host of the app's own never has it.
        if (isComposeNode(node) || is(node, COMPOSE_VIEW)) return false;
        AccessibilityNodeInfo first = Ask.child(node, 0);
        return first == null || !isComposeNode(first);
    }

    /** A frame of a web page is about as high as the page's window. A paragraph rarely is, and a long page has thousands of those. */
    private static final int MIN_FRAME = 500;
    /** What runs out of a frame is among its last parts: after it come at most a footer and places for dialogs. */
    private static final int LAST_PARTS = 4;
    private static final int MAX_FRAMES = 8;
    /** So many parts are asked for to tell whether one node is such a frame. */
    private static final int MAX_PARTS = 40;

    /**
     * How many parts one walk down a tree may ask for to find such frames. The answers of a chat are above the view by the
     * hundred, each as high as a frame, and every question to the browser takes time. The frames come before them.
     */
    static Looks looks() {
        return new Looks(60, 60);
    }

    /** For a walk that is repeated until the screen is at rest: what hangs out of a section moves with the page, and a bar rests. */
    static Looks fewLooks() {
        return new Looks(0, 0);
    }

    /** What one walk may still ask for, and what it knows from that. */
    static final class Looks {
        private int frames = 100, floats, fixed;
        /** The boxes on the way to a bar that was found: a walk can come to them when it may ask for nothing more. */
        private final List<AccessibilityNodeInfo> holders = new ArrayList<>();

        private Looks(int floats, int fixed) {
            this.floats = floats;
            this.fixed = fixed;
        }
    }

    /** A page has its header among the first parts of a box, and what it lays over itself among the last. */
    private static final int FIRST_BOXES = 4, LAST_BOXES = 8;
    /** So many parts of one box are asked for, and on each level of it so many from either end. */
    private static final int MAX_FIXED = 8, ENDS = 2;
    /**
     * Such a box is no higher than the bar it holds the place of, and most often has no height at all, or it is a footer. The
     * sections of a long text are higher, and each question costs a millisecond.
     */
    private static final int MAX_BOX = 1000;

    /** A section with some lines beside such a box is higher than this. Many a page has dozens of small ones, with few parts. */
    private static final int MIN_SECTION = 100, SMALL_PARTS = 8;
    /** Nothing hangs out of these, and a page has hundreds of them. */
    private static final java.util.Set<String> TEXTS = new java.util.HashSet<>(java.util.Arrays.asList(
            "paragraph", "heading", "link", "button", "staticText", "listItem", "row", "cell", "gridCell"));

    /** Nor is a bar in these. */
    private static final java.util.Set<String> CONTENTS = new java.util.HashSet<>(java.util.Arrays.asList(
            "figure", "figcaption", "image", "blockquote", "code", "pre", "math", "mathMLMath", "grid", "listBox", "note", "term", "definition",
            "descriptionList", "descriptionListTerm", "descriptionListDetail", "superscript", "subscript", "strong", "emphasis", "mark", "time"));

    /** What hangs out of a section is hardly ever higher than some screens. */
    private static final int MAX_FLOAT = 7000;

    /**
     * Whether something in node, a section of a web page that ends above b, its place at the edge of the view, reaches into
     * the view: the box with the facts beside an article is in its first section, and most often longer than that. It can
     * be any part of it, so that all of them are asked for, and only in what ends not far above the view.
     */
    private static boolean holdsFloat(AccessibilityNodeInfo node, Rect b, Looks looks) {
        if (looks.floats <= 0 || b.top - bottom(node, b) > MAX_FLOAT || !TouchPoint.ofChrome(node) || node.isScrollable()
                || TEXTS.contains(TouchPoint.role(node))) return false;
        int[] left = {Math.min(bottom(node, b) - top(node, b) < MIN_FRAME ? SMALL_PARTS : MAX_PARTS, looks.floats)};
        looks.floats -= left[0];
        boolean is = runsOut(node, 0, left, MAX_PARTS, MIN_SECTION);
        looks.floats += left[0];
        return is;
    }

    /**
     * Whether something in node, a box of a web page that is out of view, is on the screen all the same: a header or a
     * notice that the page keeps in its place there. The box holds the place that the header has in the text, which
     * scrolls away, or stands at the end of the page. What such a bar covers calls itself visible.
     */
    private static boolean holdsFixed(AccessibilityNodeInfo node, Rect place, Looks looks) {
        if (looks.fixed <= 0 || bottom(node, place) - top(node, place) > MAX_BOX || !TouchPoint.ofChrome(node)) return false;
        int left = Math.min(MAX_FIXED, looks.fixed);
        looks.fixed -= left;
        List<AccessibilityNodeInfo> boxes = new ArrayList<>();
        // Which of them each one is in.
        List<Integer> in = new ArrayList<>();
        boxes.add(node);
        in.add(0);
        Rect b = new Rect();
        boolean is = false;
        for (int at = 0; !is && at < boxes.size(); at++) {
            AccessibilityNodeInfo box = boxes.get(at);
            String role = TouchPoint.role(box);
            if (box.isScrollable() || TEXTS.contains(role) || CONTENTS.contains(role)) continue;
            for (int i = 0, count = box.getChildCount(); !is && i < count && left > 0; i++) {
                if (i == ENDS) i = Math.max(i, count - ENDS);
                left--;
                AccessibilityNodeInfo k = Ask.child(box, i);
                if (k == null) continue;
                k.getBoundsInScreen(b);
                is = k.isVisibleToUser() && !isOffscreen(k) && !b.isEmpty();
                if (k.getChildCount() == 0) continue;
                boxes.add(k);
                in.add(at);
            }
            for (int i = at; is && i > 0; i = in.get(i)) looks.holders.add(boxes.get(i));
        }
        looks.fixed += left;
        return is;
    }

    /** The browser rounds the bounds of a node and of what is in it separately. */
    private static final int SLACK = 2;

    /**
     * Whether something in node, a part of a web page, goes on below its lower edge. Many pages give their outer frames
     * the height of one screen ("height: 100%") and let the text run out of them. Once such a page is scrolled on, its
     * frames are above the screen and call themselves invisible, and all that is on the screen is in them.
     */
    static boolean runsOut(AccessibilityNodeInfo node) {
        return runsOut(node, looks());
    }

    private static boolean runsOut(AccessibilityNodeInfo node, Looks looks) {
        if (looks.frames <= 0 || !TouchPoint.ofChrome(node) || node.isScrollable()) return false;
        int[] left = {Math.min(MAX_PARTS, looks.frames)};
        looks.frames -= left[0];
        boolean is = runsOut(node, 0, left, LAST_PARTS, MIN_FRAME);
        looks.frames += left[0];
        return is;
    }

    /** The same for a node that is nearly as high as the page's window, which has this height, itself. */
    static boolean isFrame(AccessibilityNodeInfo node, int window) {
        Rect b = new Rect();
        node.getBoundsInScreen(b);
        return (bottom(node, b) - top(node, b)) * 4L >= window * 3L && runsOut(node);
    }

    /**
     * @param most so many of the last parts of each node are looked at
     * @param least the height from which on node counts
     */
    private static boolean runsOut(AccessibilityNodeInfo node, int depth, int[] left, int most, int least) {
        Rect b = new Rect();
        node.getBoundsInScreen(b);
        int end = bottom(node, b), count = node.getChildCount();
        if (depth == MAX_FRAMES || end - top(node, b) < least) return false;
        List<AccessibilityNodeInfo> parts = new ArrayList<>();
        for (int i = count - 1; i >= Math.max(0, count - most) && left[0] > 0; i--) {
            left[0]--;
            AccessibilityNodeInfo k = Ask.child(node, i);
            if (k == null) continue;
            k.getBoundsInScreen(b);
            // What is above the screen as well shows nothing, however far it goes, unless it is such a frame itself.
            if (bottom(k, b) > end + SLACK && (k.isVisibleToUser() || !isAbove(k, b))) return true;
            if (!k.isScrollable()) parts.add(k);
        }
        for (AccessibilityNodeInfo k : parts) if (runsOut(k, depth + 1, left, most, MIN_FRAME)) return true;
        return false;
    }

    /** Whether node, which has these bounds and does not show, lies above the part of the page on screen. The browser cuts bounds off there. */
    private static boolean isAbove(AccessibilityNodeInfo node, Rect b) {
        return top(node, b) < b.top;
    }

    /** The upper edge of node, which has these bounds, also when a browser cut them off there. */
    static int top(AccessibilityNodeInfo node, Rect b) {
        return node.getExtras().getInt(WebScroll.TOP, b.top);
    }

    static int bottom(AccessibilityNodeInfo node, Rect b) {
        return node.getExtras().getInt(WebScroll.BOTTOM, b.bottom);
    }

    private static boolean isComposeNode(AccessibilityNodeInfo n) {
        return n.getAvailableExtraData().contains(COMPOSE_NODE);
    }

    private static boolean is(AccessibilityNodeInfo n, String cls) {
        CharSequence c = n.getClassName();
        return c != null && cls.contentEquals(c);
    }
}
