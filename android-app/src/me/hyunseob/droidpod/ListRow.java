package me.hyunseob.droidpod;

import java.util.ArrayList;
import java.util.List;

/**
 * One row of a list as one read of the screen shows it. A row at the edge of
 * the list may be cut off and then shows only some of its labels, so the row
 * read_list reports is put together from every glimpse of it: {@link #whole}.
 * No Android types, so that it is tested on a plain JVM.
 */
final class ListRow {
    List<String> texts;
    List<String> descs;
    String resId;
    String cls;
    /** Left, top, right and bottom on the screen. */
    int[] bounds;
    /** A section header (group_selector), not an item. */
    boolean header;
    /** Touches the edge the list comes from, or the one it goes to: it may be cut off there. */
    boolean atStart;
    boolean atEnd;
    /** The view it was read from; equal for the same view on another screen. */
    Object view;
    /** Its place in the list, when the list tells it; else null. */
    Object place;
    /** That place counted from the end the reading comes from, which rows loaded at the other end do not change; or null. */
    Object number;
    /** It holds more labels than were read. */
    boolean cut;
    /** The rows in it, when it may turn out to be a wrapper of rows, and what it is known by then; else null. */
    List<ListRow> parts;
    Object asWrapper, asSection;
    /** Compared first: what this glimpse shows, not where. */
    final String key;
    /** The first text is what the row itself says; else it is only the first thing in it that says something. */
    private final boolean own;
    /** The reported row this glimpse belongs to; itself until it is lined up with an earlier one. */
    ListRow whole = this;

    ListRow(List<String> texts, List<String> descs, String resId, String cls, int... bounds) {
        this(false, texts, descs, resId, cls, bounds);
    }

    ListRow(boolean own, List<String> texts, List<String> descs, String resId, String cls, int... bounds) {
        this.own = own;
        this.texts = texts;
        this.descs = descs;
        this.resId = resId;
        this.cls = cls;
        this.bounds = bounds;
        key = ListMerge.key(telling(texts), telling(descs), resId, cls);
    }

    /**
     * These labels, without those that the row's own text says already: the cells of a table's row are in it and come as
     * labels of their own as well, some of them only on one of two screens.
     */
    private String telling(List<String> labels) {
        if (!own || texts.isEmpty() || labels.isEmpty()) return String.join(" | ", labels);
        String said = ' ' + texts.get(0) + ' ';
        List<String> left = new ArrayList<>();
        for (int i = 0; i < labels.size(); i++) {
            if (i == 0 && labels == texts || !said.contains(' ' + labels.get(i) + ' ')) left.add(labels.get(i));
        }
        return String.join(" | ", left);
    }

    /** The same glimpse, tied to no reported row. */
    ListRow(ListRow g) {
        this(g.own, g.texts, g.descs, g.resId, g.cls, g.bounds);
        header = g.header;
        atStart = g.atStart;
        atEnd = g.atEnd;
        view = g.view;
        place = g.place;
        number = g.number;
        cut = g.cut;
    }

    /** Read from that view. */
    ListRow at(Object view) {
        this.view = view;
        return this;
    }

    /** Its labels joined in reading order. */
    String text() {
        return String.join(" | ", texts);
    }

    String desc() {
        return String.join(" | ", descs);
    }

    List<String> labels() {
        List<String> all = new ArrayList<>(texts);
        all.addAll(descs);
        return all;
    }

    /** Takes over what another glimpse of the same row shows beyond this one; whether there was anything. */
    boolean take(ListRow g, boolean up) {
        List<String> mine = labels();
        List<String> its = g.labels();
        cut |= g.cut;
        if (holds(mine, its)) return false;
        if (holds(its, mine)) {
            texts = g.texts;
            descs = g.descs;
            resId = g.resId;
            cls = g.cls;
            bounds = g.bounds;
        } else {
            // Taller than the list: the start and the rest were never on screen together.
            texts = up ? union(g.texts, texts) : union(texts, g.texts);
            descs = up ? union(g.descs, descs) : union(descs, g.descs);
        }
        return true;
    }

    /** Whether all has each of some, and as often: a name comes again with every message. */
    static boolean holds(List<String> all, List<String> some) {
        List<String> left = new ArrayList<>(all);
        for (String s : some) if (!left.remove(s)) return false;
        return true;
    }

    /** What follows on a is lined up as the rows of a list are. Without a shared run only what a does not say yet is new. */
    private static List<String> union(List<String> a, List<String> b) {
        List<String> all = new ArrayList<>(a);
        ListMerge.Result r = ListMerge.merge(a, b);
        for (String s : b.subList(r.fresh, b.size())) if (r.aligned() || !all.contains(s)) all.add(s);
        return all;
    }
}
