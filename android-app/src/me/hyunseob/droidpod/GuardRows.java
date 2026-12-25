package me.hyunseob.droidpod;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tells which rows of the notification shade belong to protected apps. A row
 * is more than its text: its buttons act for the app, a tap opens it and a
 * swipe dismisses it. So one text that gives a row away covers all of it.
 *
 * <p>One object serves one look at the screen. It judges a row when a walk
 * first meets it and remembers the answer, so nothing is read while no row is
 * met. Plain Java over {@link Tree}, so it runs in the JVM tests.
 */
final class GuardRows<N> {
    /** The views of the system UI, as far as they matter here. */
    interface Tree<N> {
        /** The full resource name, or "". */
        String id(N n);

        /** Text, description and whatever else the view says. */
        List<String> says(N n);

        N parent(N n);

        /** All of them: a row that is half scrolled away still belongs to its app. */
        List<N> children(N n);

        boolean scrolls(N n);

        boolean visible(N n);

        /** Left, top, right and bottom on the screen. */
        int[] bounds(N n);

        /** Whether it covers no more than half of the screen. */
        boolean small(N n);
    }

    /** What one notification says (normalized, see {@link GuardText}), and the app that posted it. */
    static final class Shown {
        final String pkg;
        final Set<String> titles = new HashSet<>();
        final Set<String> bodies = new HashSet<>();
        /** What else it can show, such as the name of an account. */
        final Set<String> others = new HashSet<>();
        /** Android kept the text from DroidPod: what the shade shows is not known. */
        boolean withheld;
        /** The same, known for sure: the text is Android's own notice. */
        boolean standIn;
        boolean clearable;
        /** Its row is as far out of reach as any, but may be in a picture, and its words are no secret elsewhere. */
        boolean plain;

        Shown(String pkg) {
            this.pkg = pkg;
        }

        Set<String> texts() {
            Set<String> all = new HashSet<>(titles);
            all.addAll(bodies);
            all.addAll(others);
            return all;
        }

        /** Whether a row that says all this shows this notification, by its title and its text. */
        boolean isIn(Collection<String> row) {
            if (withheld || (titles.isEmpty() && bodies.isEmpty())) return false;
            return anyIn(titles, row) && anyIn(bodies, row);
        }

        private static boolean anyIn(Set<String> texts, Collection<String> row) {
            if (texts.isEmpty()) return true;
            for (String s : row) if (GuardText.shows(s, texts)) return true;
            return false;
        }

        boolean same(Shown o) {
            return pkg.equals(o.pkg) && titles.equals(o.titles) && bodies.equals(o.bodies) && others.equals(o.others)
                    && withheld == o.withheld && clearable == o.clearable && plain == o.plain;
        }
    }

    /** Which apps are protected. */
    interface Apps {
        boolean covers(String pkg);
    }

    /** What is known of the notifications that are up. */
    static final class Known {
        /** Nothing of a protected app is up, so there is no row to look for. */
        static final Known NOTHING = new Known(Collections.<Shown>emptyList(), pkg -> false, false);

        final Set<String> hidden;
        private final List<Shown> guarded = new ArrayList<>();
        /** Those of them that are {@link Shown#plain}; hidden has none of their texts. */
        private final List<Shown> plain = new ArrayList<>();
        private final List<Shown> open = new ArrayList<>();
        private final boolean withheld;
        /** "Clear all" would dismiss one of a protected app's. */
        final boolean clearable;
        /** See {@link #unsure}. */
        final boolean unsure;

        private Known(Collection<Shown> all, Apps apps, boolean unsure) {
            Set<String> texts = new HashSet<>();
            boolean unknown = false, clears = false;
            for (Shown s : all) {
                if (!apps.covers(s.pkg)) {
                    open.add(s);
                    continue;
                }
                clears |= s.clearable;
                if (s.plain) {
                    plain.add(s);
                    continue;
                }
                unknown |= s.withheld;
                // Android's stand-in names the app, which the Quick Settings or an icon may do as well.
                if (s.withheld) continue;
                guarded.add(s);
                texts.addAll(s.texts());
            }
            hidden = GuardText.freeze(texts);
            withheld = unknown | unsure;
            clearable = clears | unsure;
            this.unsure = unsure;
        }

        static Known of(Collection<Shown> all, Apps apps) {
            Known k = new Known(all, apps, false);
            return k.hidden.isEmpty() && k.plain.isEmpty() && !k.withheld && !k.clearable ? NOTHING : k;
        }

        /**
         * While Android does not tell DroidPod what comes and goes: all is what was heard of before, and any row that
         * is not in it may be a protected app's.
         */
        static Known unsure(Collection<Shown> all, Apps apps) {
            return new Known(all, apps, true);
        }
    }

    private static final String SYSTEM_UI = "com.android.systemui:id/";
    /** A notification in the shade, on the lock screen or in a banner. One inside another is part of its group. */
    static final String ROW = SYSTEM_UI + "expandableNotificationRow";
    /** Samsung's "Brief" pop-up for a new notification, a window of its own and its default style. */
    static final String BRIEF = SYSTEM_UI + "noti_morph_view";
    /** What a media app's notification is shown as. */
    static final String PLAYER = SYSTEM_UI + "qs_media_controls";
    /** The buttons that dismiss every notification, or all the silent ones; other makers name them otherwise. */
    private static final List<String> CLEAR_ALL = Arrays.asList("dismiss_text", "clear_all", "dismiss_all");

    /** No notification has this many views. */
    private static final int MAX_NODES = 1500;
    private static final int MAX_DEPTH = 100;

    private final Tree<N> tree;
    private final Known known;
    private final Map<N, Boolean> judged = new ConcurrentHashMap<>();
    /** The lists that were looked at, and whether their rows carry Android's name. */
    private final Map<N, Boolean> named = new ConcurrentHashMap<>();

    GuardRows(Tree<N> tree, Known known) {
        this.tree = tree;
        this.known = known;
    }

    /** Whether a row may be covered only because nobody knows whose it is, see {@link Known#unsure}. */
    boolean isUnsure() {
        return known.unsure;
    }

    /** Whether n, a view of the system UI, is the row of a protected app's notification. */
    boolean covers(N n) {
        if (known == Known.NOTHING) return false;
        String id = tree.id(n);
        boolean row = isRow(id);
        N parent = row ? null : tree.parent(n);
        if (!row && !isEntry(n, parent)) return false;
        Boolean before = judged.get(n);
        if (before != null) return before;
        boolean mine = row ? judge(n, !PLAYER.equals(id)) : judgeEntry(n, tree.id(parent));
        judged.put(n, mine);
        return mine;
    }

    private static boolean isRow(String id) {
        return ROW.equals(id) || BRIEF.equals(id) || PLAYER.equals(id);
    }

    /** What an input would do to a protected app's notification. */
    enum Reach { NOTHING, ROW, CLEAR_ALL }

    /** For an action on n itself. */
    Reach of(N n) {
        if (known == Known.NOTHING) return Reach.NOTHING;
        if (!tree.scrolls(n) && clearsInside(n, 2)) return Reach.CLEAR_ALL;
        N at = n;
        for (int up = 0; at != null && up < MAX_DEPTH; up++) {
            if (covers(at)) return Reach.ROW;
            if (clears(at)) return Reach.CLEAR_ALL;
            at = tree.parent(at);
        }
        return Reach.NOTHING;
    }

    /**
     * For a touch at a point of root's window. The list takes a swipe that
     * starts beside a row for one of that row, so the row counts for the whole
     * width of the list.
     */
    Reach at(N root, int x, int y) {
        if (known == Known.NOTHING || root == null) return Reach.NOTHING;
        ArrayDeque<N> left = new ArrayDeque<>();
        left.add(root);
        for (int seen = 0; !left.isEmpty() && seen < MAX_NODES; seen++) {
            N n = left.poll();
            int[] list = null;
            for (N c : tree.children(n)) {
                int[] b = tree.bounds(c);
                if (y < b[1] || y >= b[3]) continue;
                boolean inside = x >= b[0] && x < b[2];
                if (tree.visible(c)) {
                    if (inside && clears(c)) return Reach.CLEAR_ALL;
                    if (list == null) list = tree.bounds(n);
                    if ((inside || x >= list[0] && x < list[2]) && covers(c)) return Reach.ROW;
                }
                if (inside) left.add(c);
            }
        }
        return Reach.NOTHING;
    }

    /** A click on a text goes to the button around it. */
    private boolean clearsInside(N n, int depth) {
        if (!known.clearable) return false;
        if (clears(n)) return true;
        if (depth == 0) return false;
        for (N c : tree.children(n)) if (clearsInside(c, depth - 1)) return true;
        return false;
    }

    /** Whether n dismisses a protected app's notification along with all the others. */
    private boolean clears(N n) {
        if (!known.clearable) return false;
        String id = tree.id(n);
        if (!id.startsWith(SYSTEM_UI)) return false;
        for (String name : CLEAR_ALL) if (id.contains(name)) return true;
        return false;
    }

    /**
     * An entry of a scrolling list. Where the system UI does not name its rows
     * as Android does, that is what a row is; Quick Settings scroll as well.
     */
    private boolean isEntry(N n, N parent) {
        if (parent == null || !tree.scrolls(parent)) return false;
        String list = tree.id(parent);
        return !list.contains("qs") && !list.contains("quick") && !list.contains("tile") && !namesRows(parent)
                && tree.small(n);
    }

    private boolean namesRows(N list) {
        Boolean before = named.get(list);
        if (before != null) return before;
        boolean found = false;
        for (N c : tree.children(list)) found |= ROW.equals(tree.id(c));
        named.put(list, found);
        return found;
    }

    private boolean judge(N row, boolean notification) {
        List<N> group = new ArrayList<>();
        List<String> said = new ArrayList<>();
        // What cannot be checked to its end is not shown.
        if (!read(row, said, group) || isGuarded(said)) return true;
        boolean strict = known.withheld && notification;
        if (group.isEmpty()) return strict && !isOpen(said);
        if (!strict && !isSuspicious(said) && !namesPlain(said)) return false;
        // The heading of a group says nothing of its own, and Android can put several apps under one:
        // what counts is each notification in it.
        for (N g : group) {
            List<String> one = new ArrayList<>();
            List<N> deeper = new ArrayList<>();
            if (!read(g, one, deeper)) return true;
            if (deeper.isEmpty() && (isGuarded(one) || strict && !isOpen(one))) return true;
        }
        return false;
    }

    private boolean judgeEntry(N entry, String list) {
        List<N> rows = new ArrayList<>();
        List<String> said = new ArrayList<>();
        boolean whole = read(entry, said, rows);
        // These are judged one by one.
        if (!rows.isEmpty()) return false;
        if (isGuarded(said)) return true;
        return known.withheld && list.contains("notification") && (!whole || !isOpen(said));
    }

    /**
     * A row with a text of a protected app's notification in it is that app's,
     * unless all of it is another app's and the text only happens to be in
     * both: two chats with the same person, or "Messages" as a name and as a word.
     */
    private boolean isGuarded(List<String> said) {
        if (saysPlain(said)) return true;
        if (!isSuspicious(said) && !namesPlain(said)) return false;
        for (Shown s : known.guarded) if (s.isIn(said)) return true;
        return !isOpen(said);
    }

    private boolean isSuspicious(List<String> said) {
        for (String s : said) if (GuardText.matches(s, known.hidden)) return true;
        return false;
    }

    private boolean saysPlain(List<String> said) {
        for (Shown s : known.plain) if (s.isIn(said)) return true;
        return false;
    }

    /**
     * Whether a view says just what a plain one does, such as its name: a row that is being drawn anew, or the
     * app's entry with a Stop button in a list of the system UI. In a longer text the name is only a word.
     */
    private boolean namesPlain(List<String> said) {
        for (Shown s : known.plain) {
            Set<String> texts = s.texts();
            for (String t : said) if (texts.contains(GuardText.normalize(t))) return true;
        }
        return false;
    }

    /**
     * Whether a picture may show row, which {@link #covers} has found: there is nothing in it but
     * {@link Shown#plain plain} notifications and, in a group, those of other apps.
     */
    boolean isPlain(N row) {
        if (known.plain.isEmpty()) return false;
        List<N> each = new ArrayList<>();
        List<String> said = new ArrayList<>();
        if (!read(row, said, each) || isSuspicious(said)) return false;
        if (each.isEmpty()) each.add(row);
        for (N n : each) {
            List<String> one = new ArrayList<>();
            if (!read(n, one, new ArrayList<>()) || !saysPlain(one) && !isOpen(one)) return false;
        }
        return true;
    }

    private boolean isOpen(List<String> said) {
        for (Shown s : known.open) if (s.isIn(said)) return true;
        return false;
    }

    /** Collects what the views in top say and the rows inside it. False when there are too many to look at. */
    private boolean read(N top, List<String> said, List<N> rows) {
        ArrayDeque<N> left = new ArrayDeque<>();
        left.add(top);
        for (int seen = 0; !left.isEmpty(); seen++) {
            if (seen >= MAX_NODES) return false;
            N n = left.poll();
            if (n != top) {
                if (isRow(tree.id(n))) rows.add(n);
            }
            for (String s : tree.says(n)) if (!s.isEmpty()) said.add(s);
            left.addAll(tree.children(n));
        }
        return true;
    }
}
