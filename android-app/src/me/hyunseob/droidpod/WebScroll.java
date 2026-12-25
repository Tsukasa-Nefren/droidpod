package me.hyunseob.droidpod;

import android.graphics.Rect;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Scrolls a web page on where its own actions do not.
 *
 * <p>Chromium keeps offering the scroll actions a page had when it was first
 * read: "down" at its end, no "up" though it was scrolled down since. And when
 * the view of a page got smaller (split screen), "down" is accepted but stops
 * where the page ended in the higher view, so that its last part stays out of
 * reach. Whether a page goes on is therefore told by what lies beyond its
 * edge, and asking for that to be shown brings it on screen.
 */
final class WebScroll {
    /** Reads of nodes for one search; each is a call into the browser. */
    private static final int MAX_READS = 200;
    /** So many children in a row that were scrolled past, and those before them were as well. */
    private static final int PASSED = 4;
    /** The browser rounds the bounds of a node and of its page separately. */
    private static final int SLACK = 2;

    static final String TOP = "AccessibilityNodeInfo.unclippedTop", BOTTOM = "AccessibilityNodeInfo.unclippedBottom";
    static final String LEFT = "AccessibilityNodeInfo.unclippedLeft", RIGHT = "AccessibilityNodeInfo.unclippedRight";

    private final Rect view = new Rect();
    private final String dir;
    private final boolean forward, across;
    private int reads;
    /** The nearest node of the page beyond its edge in this direction; null when the page ends there. */
    final AccessibilityNodeInfo next;
    /** How much was seen beyond the edge, not a full count. */
    private int left;

    private WebScroll(AccessibilityNodeInfo page, String dir) {
        page.getBoundsInScreen(view);
        this.dir = dir;
        forward = "down".equals(dir) || "right".equals(dir);
        across = "left".equals(dir) || "right".equals(dir);
        next = nearest(page, 0, !isPage(page));
    }

    /** The page as a whole, not a list in it. */
    static boolean isPage(AccessibilityNodeInfo n) {
        return "rootWebArea".contentEquals(String.valueOf(n.getExtras().get("AccessibilityNodeInfo.chromeRole")));
    }

    static WebScroll beyond(AccessibilityNodeInfo page, String dir) {
        return new WebScroll(page, dir);
    }

    /**
     * Whether the page goes on in this direction.
     *
     * @param shown next was asked for already and did not come: when nothing else is there, it is something kept
     *              off the page, such as a "Skip to content" link above it
     */
    boolean goesOn(boolean shown) {
        return next != null && (left > 1 || !shown);
    }

    /** How far the page goes when next is shown, which brings its middle to the middle of the view; or -1, see distance. */
    private int way() {
        int off = distance(next);
        if (off < 0) return -1;
        Bundle e = next.getExtras();
        int length = across ? e.getInt(RIGHT) - e.getInt(LEFT) : e.getInt(BOTTOM) - e.getInt(TOP);
        return off + (length + (across ? view.width() : view.height())) / 2;
    }

    /** Whether next can be shown without a part of the page left out. */
    boolean isNear() {
        return next != null && way() <= (across ? view.width() : view.height());
    }

    /** Whether a page that does not scroll goes on. One or two things may be a closed bar kept off a short page. */
    boolean holdsMore() {
        return left > 2;
    }

    /**
     * The browser cuts bounds off at the edge: what is beyond it lies on the edge with no height, and is not visible.
     *
     * @param own whether n is in the list itself, and in none inside it: what a list hides near its edge is called visible
     */
    private boolean isBeyond(AccessibilityNodeInfo n, boolean own) {
        return n != null && (!n.isVisibleToUser() || own && Visibility.isOffscreen(n)) && isOut(n, forward) && !isNothing(n)
                // To show a frame that the page runs out of would go back to its start.
                && !("up".equals(dir) && Visibility.runsOut(n));
    }

    /** Whether n lies past the edge that the page comes from (or, onward, past the one it goes to). */
    private boolean isOut(AccessibilityNodeInfo n, boolean onward) {
        Rect b = new Rect();
        n.getBoundsInScreen(b);
        if (b.left == 0 && b.top == 0 && b.right == 0 && b.bottom == 0) return false;
        if (across) return onward ? b.left >= view.right - SLACK : b.right <= view.left + SLACK;
        return onward ? b.top >= view.bottom - SLACK : b.bottom <= view.top + SLACK;
    }

    /** What a tree leaves out of a page, or of a list in it. It looks at every node once and asks for no more. */
    static final class Rest {
        /** One or two things can be closed bars, see {@link #holdsMore}. */
        private static final int MORE = 3;

        private final Rect view;
        private int below, far;
        private boolean above;

        Rest(Rect view) {
            this.view = view;
        }

        void add(AccessibilityNodeInfo n) {
            if (far >= MORE) return;
            Rect b = new Rect();
            n.getBoundsInScreen(b);
            if (b.top < view.bottom - SLACK) {
                above |= b.bottom <= view.top + SLACK && b.bottom > 0;
            } else if (!isNothing(n)) {
                int away = n.getExtras().getInt(TOP, view.bottom + SLACK + 1) - view.bottom;
                // Right at the edge starts a closed sheet or bar that a page keeps off the screen.
                if (Math.abs(away) > SLACK) below++;
                if (away > view.height()) far++;
            }
        }

        /**
         * Whether the page goes on below. Where the browser said that it ended, what a closed sheet holds can be left,
         * and that is no farther away than the page is high. Things beyond that came since, as the next rows of a list.
         * Of a list in the page nobody says where it stands: past its top, only what is that far away counts.
         */
        boolean goesOn(AccessibilityNodeInfo page) {
            return below >= MORE && (far >= MORE || !above || isPage(page) && !told(page.getWindowId()).atEnd);
        }
    }

    /** Where a list in a page has more than it shows: null for nowhere, else whether that is above, too. Its rows come first: they are what is asked for. */
    static Boolean holdsMore(AccessibilityNodeInfo list) {
        Rect view = new Rect(), b = new Rect();
        list.getBoundsInScreen(view);
        Rest rest = new Rest(view);
        // Where the page cuts the list off, what is above that is out of the page's view and not of the list's.
        int over = 0, top = Visibility.top(list, view);
        ArrayDeque<AccessibilityNodeInfo> in = new ArrayDeque<>();
        in.add(list);
        for (int reads = 0; !in.isEmpty() && reads < MAX_READS; ) {
            AccessibilityNodeInfo n = in.poll();
            for (int i = 0; i < n.getChildCount() && reads < MAX_READS; i++, reads++) {
                AccessibilityNodeInfo k = Ask.child(n, i);
                if (k == null) continue;
                rest.add(k);
                // What a list hides within the page's view calls itself visible.
                if (k.isVisibleToUser()) in.add(k);
                if (k.isVisibleToUser() && !Visibility.isOffscreen(k)) continue;
                k.getBoundsInScreen(b);
                // Right at the edge is what the list keeps out of its view.
                if (b.bottom > 0 && b.bottom <= view.top + SLACK && !isNothing(k) && top - Visibility.bottom(k, b) > SLACK) over++;
            }
        }
        return over >= Rest.MORE ? Boolean.TRUE : rest.goesOn(list) ? Boolean.FALSE : null;
    }

    /** An empty box of no height, where a page puts its dialogs: many end with one, and to show it is to go to their end. */
    private static boolean isNothing(AccessibilityNodeInfo n) {
        if (n.getChildCount() > 0 || n.getText() != null && n.getText().length() > 0) return false;
        Bundle e = n.getExtras();
        return e.containsKey(TOP) && e.getInt(TOP) == e.getInt(BOTTOM, -1);
    }

    /** How far beyond the edge n starts, or -1 when the browser does not tell. */
    private int distance(AccessibilityNodeInfo n) {
        String side = across ? forward ? LEFT : RIGHT : forward ? TOP : BOTTOM;
        if (!n.getExtras().containsKey(side)) return -1;
        int at = n.getExtras().getInt(side);
        return Math.max(0, forward ? at - (across ? view.right : view.bottom) : (across ? view.left : view.top) - at);
    }

    private boolean reachesEdge(AccessibilityNodeInfo n) {
        Rect b = new Rect();
        n.getBoundsInScreen(b);
        switch (dir) {
            case "up": return b.top <= view.top + SLACK;
            case "left": return b.left <= view.left + SLACK;
            case "right": return b.right >= view.right - SLACK;
            default: return b.bottom >= view.bottom - SLACK;
        }
    }

    /** Child i counted in the direction of the scroll. */
    private AccessibilityNodeInfo kid(AccessibilityNodeInfo n, int count, int i) {
        reads++;
        return Ask.child(n, forward ? i : count - 1 - i);
    }

    /**
     * Children follow each other on the page, so the first one beyond the edge is found by halving. What a page keeps
     * on the screen (bars, a round button over the list) mostly comes last and says nothing about the others.
     */
    private AccessibilityNodeInfo nearest(AccessibilityNodeInfo n, int depth, boolean own) {
        int count = n.getChildCount();
        if (count == 0 || depth > 30) return null;
        AccessibilityNodeInfo first = null, in = null;
        int at = count - 1;
        int passed = 0;
        for (; at >= 0 && first == null && passed < PASSED && reads < MAX_READS; at--) {
            AccessibilityNodeInfo k = kid(n, count, at);
            if (isBeyond(k, own)) first = k;
            else in = earlier(cutOff(k, depth, own), in);
            passed = k != null && isOut(k, !forward) ? passed + 1 : 0;
        }
        if (first != null) {
            int last = at + 1, lo = 0, hi = last;
            while (lo < hi && reads < MAX_READS) {
                int mid = (lo + hi) >>> 1;
                AccessibilityNodeInfo k = kid(n, count, mid);
                if (isBeyond(k, own)) {
                    first = k;
                    hi = mid;
                } else {
                    lo = mid + 1;
                }
            }
            left += last + 1 - lo;
            // One before it may be cut off by the edge and hold something nearer, or lie beyond as well.
            passed = 0;
            for (int i = lo - 1; i >= 0 && passed < PASSED && reads < MAX_READS; i--) {
                AccessibilityNodeInfo k = kid(n, count, i);
                if (isBeyond(k, own)) {
                    first = k;
                    left++;
                } else {
                    in = earlier(cutOff(k, depth, own), in);
                }
                passed = k != null && isOut(k, !forward) ? passed + 1 : 0;
            }
        }
        // A whole section would be centred, and its start skipped: take the piece of it that is nearest.
        while (first != null && first.getChildCount() > 0 && reads < MAX_READS) {
            AccessibilityNodeInfo piece = null;
            for (int i = 0; piece == null && i < Math.min(PASSED, first.getChildCount()); i++) {
                AccessibilityNodeInfo k = kid(first, first.getChildCount(), i);
                if (isBeyond(k, own)) piece = k;
            }
            if (piece == null) break;
            left += first.getChildCount() - 1;
            first = piece;
        }
        return earlier(in, first);
    }

    /** What is beyond the edge in k, when k is cut off there or the page runs out of it. */
    private AccessibilityNodeInfo cutOff(AccessibilityNodeInfo k, int depth, boolean own) {
        return k != null && (k.isVisibleToUser() && reachesEdge(k) || !across && Visibility.runsOut(k))
                ? nearest(k, depth + 1, own && !k.isScrollable()) : null;
    }

    /** The one that comes first on the page, unless the other is nearer by half a screen: another column may go on there. */
    private AccessibilityNodeInfo earlier(AccessibilityNodeInfo a, AccessibilityNodeInfo b) {
        if (a == null || b == null) return a == null ? b : a;
        int far = distance(a), near = distance(b);
        return near >= 0 && near + (across ? view.width() : view.height()) / 2 < far ? b : a;
    }

    /**
     * Of one window: when the last action in it came back, when a page in it was last scrolled from here, when the
     * browser last said how far one can go there, and by how much the list it said that of stands beyond its end.
     */
    private static final class Told {
        volatile long actedAt, movedAt, readAt;
        volatile int beyondEnd;
        /** The page as a whole stood at its lower end when it was last scrolled. */
        volatile boolean atEnd;
        /** The same for its start. */
        volatile boolean atStart;
    }

    private static final int MAX_WINDOWS = 64;
    private static final Map<Integer, Told> told = new LinkedHashMap<Integer, Told>(16, .75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Integer, Told> eldest) {
            return size() > MAX_WINDOWS;
        }
    };

    private static Told told(int window) {
        synchronized (told) {
            Told t = told.get(window);
            if (t == null) told.put(window, t = new Told());
            return t;
        }
    }

    /**
     * Notes a scroll. The browser moves its nodes at once, but starts the next scroll from where the page was when it
     * last read all of it. It tells how far the page can go only then.
     */
    static void onEvent(AccessibilityEvent event) {
        if (event.getMaxScrollX() + event.getMaxScrollY() <= 0) return;
        int window = event.getWindowId();
        long now = SystemClock.uptimeMillis();
        if (window < 0) {
            // Nobody knows whose it is: as good as one of each.
            synchronized (told) {
                for (Told t : told.values()) t.readAt = now;
            }
            return;
        }
        Told t = told(window);
        t.readAt = now;
        t.beyondEnd = event.getScrollY() - event.getMaxScrollY();
        if (!"android.webkit.WebView".contentEquals(String.valueOf(event.getClassName()))) return;
        t.atEnd = t.beyondEnd >= -SLACK;
        t.atStart = event.getScrollY() <= SLACK;
    }

    /**
     * Whether a page as a whole that does not move on stands at that end: what seems to be left there, such as the links
     * above it for a keyboard or a closed sheet below, is kept off the page. The browser said so of the page last scrolled,
     * which can have been another one in this window, or shorter then: much of this one lies far off in that case.
     *
     * @param shown the last step asked for what is left there, and that did not come
     */
    static boolean standsAtEnd(AccessibilityNodeInfo page, String dir, boolean shown) {
        if (!isPage(page)) return false;
        Told t = told(page.getWindowId());
        if ("up".equals(dir)) return t.atStart && !goesFar(page, true);
        return "down".equals(dir) && t.atEnd && shown && beyond(page, "up").next != null && !goesFar(page, false);
    }

    /** Whether page goes on for more than a view beyond this edge. One or two things alone may be kept there, out of everybody's sight. */
    private static boolean goesFar(AccessibilityNodeInfo page, boolean up) {
        Rect view = new Rect(), b = new Rect();
        page.getBoundsInScreen(view);
        int most = view.height() + SLACK;
        AccessibilityNodeInfo in = page;
        for (int depth = 0; depth < 12 && in != null; depth++) {
            AccessibilityNodeInfo next = null;
            int count = in.getChildCount(), far = 0;
            for (int i = 0; i < Math.min(count, PASSED); i++) {
                AccessibilityNodeInfo k = Ask.child(in, up ? i : count - 1 - i);
                if (k == null) continue;
                k.getBoundsInScreen(b);
                int top = Visibility.top(k, b), bottom = Visibility.bottom(k, b), gap = up ? view.top - bottom : top - view.bottom;
                if ((up ? view.top - top : bottom - view.bottom) <= most) {
                    // The rows run out of a frame that ends far above, and after it comes at most a place for dialogs.
                    if (next == null || !up && Visibility.runsOut(k)) next = k;
                    continue;
                }
                // A closed menu ends right at the upper edge, and can be higher than the view.
                boolean closed = up && Math.abs(gap) <= SLACK;
                if (gap <= most && !closed || ++far > 2 || up && Visibility.runsOut(k)) return true;
            }
            in = next;
        }
        return false;
    }

    /**
     * Whether a scroll back would pass rows. Of a list in a page that got more rows the browser knows the old end for
     * long, and takes a list that stands far beyond that back to it.
     */
    static boolean goesTooFarBack(AccessibilityNodeInfo list, String dir) {
        if (!"up".equals(dir)) return false;
        Rect view = new Rect();
        list.getBoundsInScreen(view);
        return told(list.getWindowId()).beyondEnd > view.height() / 2;
    }

    /** How long a page may take to show that it moved, and the browser to read it again. */
    static final long MOVE_MS = 700;
    private static final long POLL_MS = 30;

    /** An action in window came back. The caller may hear of it later, and the browser's word on a scroll come before. */
    static void acted(int window) {
        told(window).actedAt = SystemClock.uptimeMillis();
    }

    /** The last action in window asked a page to scroll, or to show something. */
    static void moves(int window) {
        Told t = told(window);
        t.movedAt = t.actedAt;
    }

    /** Whether the browser knows where the last scroll from here brought the page in window, or had the time to. */
    private static boolean isRead(int window) {
        if (window < 0) return true;
        Told t = told(window);
        long since = SystemClock.uptimeMillis() - t.movedAt;
        return t.movedAt == 0 || t.readAt > t.movedAt || since < 0 || since > MOVE_MS;
    }

    /** Waits for that. Until then the page has the bounds of one partly out of view, so a row cut off by its edge seems whole. */
    static void awaitRead(int window) {
        while (!isRead(window)) SystemClock.sleep(POLL_MS);
    }

    /**
     * How far one scroll of a page goes. Chromium scrolls a list in a page by four fifths of its height, but the page
     * itself by that share divided by the density of the screen: less than a third of the view on most phones. So the
     * action is repeated until most of the view has gone by, with a fifth of it left to be seen again, or a line of
     * text of what the bars of the page leave free.
     */
    static final class Pace {
        private static final int MARKS = 7;
        /** A page that takes longer for one answer goes by one scroll a call: each look at the marks asks for all of them. */
        private static final long SLOW_MS = 100;

        private final AccessibilityNodeInfo page;
        private final String dir;
        private final boolean across;
        private final int size, pageAction;
        /** What one scroll and one page action bring by, and what all of them may. */
        private final int step, whole, line;
        private int most;
        private boolean measured;
        private final List<AccessibilityNodeInfo> marks = new ArrayList<>();
        private final List<Integer> from = new ArrayList<>();
        /** How far it is by now, and how far the last action should have brought it. */
        private int gone, due;
        private int tries;

        /** Null for anything but a page as a whole that goes on this way; asked for before its first scroll. */
        static Pace of(AccessibilityNodeInfo page, String dir, float density) {
            if (density < 1.5f || !isPage(page)) return null;
            awaitRead(page.getWindowId());
            long at = SystemClock.uptimeMillis();
            Ask.refresh(page);
            // Watching such a page move would take longer than the scrolls it saves.
            if (SystemClock.uptimeMillis() - at > SLOW_MS) return null;
            if (beyond(page, dir).next == null) return null;
            return new Pace(page, dir, density);
        }

        private Pace(AccessibilityNodeInfo page, String dir, float density) {
            this.page = page;
            this.dir = dir;
            across = "left".equals(dir) || "right".equals(dir);
            pageAction = "up".equals(dir) ? android.R.id.accessibilityActionPageUp
                    : "left".equals(dir) ? android.R.id.accessibilityActionPageLeft
                    : "right".equals(dir) ? android.R.id.accessibilityActionPageRight : android.R.id.accessibilityActionPageDown;
            Rect b = new Rect();
            page.getBoundsInScreen(b);
            size = across ? b.width() : b.height();
            step = Math.round(size * .8f / density);
            whole = Math.round(size / density);
            most = Math.round(size * .81f);
            line = Math.round(24 * density);
            due = step;
            List<AccessibilityNodeInfo> all = new ArrayList<>();
            PhoneAccessibilityService.walk(page, n -> {
                if (n.getChildCount() == 0) all.add(n);
                return all.size() < 60;
            }, SystemClock.uptimeMillis() + MOVE_MS);
            // From all over the view: bars that stay where they are say nothing.
            for (int i = 0; i < Math.min(MARKS, all.size()); i++) {
                AccessibilityNodeInfo n = all.get(all.size() <= MARKS ? i : i * (all.size() - 1) / (MARKS - 1));
                // Android may still have it from before the last scroll.
                if (!Ask.refresh(n)) continue;
                marks.add(n);
                from.add(place(n));
            }
        }

        /** Where a node of the page is, also when it is cut off or out of view. */
        private int place(AccessibilityNodeInfo n) {
            String side = across ? LEFT : TOP;
            Rect b = new Rect();
            n.getBoundsInScreen(b);
            return n.getExtras().getInt(side, across ? b.left : b.top);
        }

        /** How far most of the marks that moved have moved. */
        private int moved() {
            List<Integer> all = new ArrayList<>();
            for (int i = 0; i < marks.size(); i++) {
                AccessibilityNodeInfo n = marks.get(i);
                int by = Ask.refresh(n) ? Math.abs(place(n) - from.get(i)) : 0;
                if (by > SLACK) all.add(by);
            }
            Collections.sort(all);
            return all.isEmpty() ? 0 : all.get(all.size() / 2);
        }

        boolean went() {
            return gone > 0;
        }

        /** The action to begin with: the one that goes further where a second one would be too much. */
        int first(int action) {
            if (step * 2 <= most || !PhoneAccessibilityService.hasAction(page, pageAction)) return action;
            due = whole;
            return pageAction;
        }

        /** What to ask the page to show when it refused to go on: it stands where it ended before it grew. Or null. */
        AccessibilityNodeInfo rest() {
            WebScroll on = beyond(page, dir);
            int way = on.next == null ? -1 : on.way();
            return way >= 0 && way <= most - gone ? on.next : null;
        }

        /**
         * Waits for what the last action did: the next one starts from where the page was last known to be, and only
         * then does the page say that it ended.
         *
         * @return the action that brings it on, or 0 when it went far enough or ends there
         */
        int next(int action, LastSeen seen) {
            int window = page.getWindowId();
            moves(window);
            long movedAt = SystemClock.uptimeMillis();
            boolean enough = gone + due + step > most;
            int was = gone;
            Boolean ended = null;
            long until = movedAt + MOVE_MS;
            for (int looks = 0, last = was; looks < 3 || SystemClock.uptimeMillis() < until; looks++, last = gone) {
                SystemClock.sleep(POLL_MS);
                gone = moved();
                if (gone == was || gone != last) continue;
                boolean read = isRead(window) || SystemClock.uptimeMillis() + POLL_MS >= until;
                if (!measured && read) {
                    // Not before: until then the bars seem to have moved along.
                    measured = true;
                    PageBars bars = seen.bars();
                    if (bars != null) most = Math.min(most, bars.bottom - bars.top - line);
                    enough = gone + step > most;
                }
                // With the last thing cut off by the edge there is nothing beyond it, but a way to go.
                if (measured && ended == null) ended = (enough || gone - was < due * 9 / 10) && beyond(page, dir).next == null;
                if (measured && enough && !ended || read) break;
            }
            // Not at rest, at its end, or by more than a share: the page scrolls in a way of its own.
            if (enough || ended == null || ended || gone - was > due * 3 / 2 || gone + step > most || ++tries == 4) return 0;
            boolean far = gone + whole <= most && PhoneAccessibilityService.hasAction(page, pageAction);
            due = far ? whole : step;
            return far ? pageAction : action;
        }
    }
}
