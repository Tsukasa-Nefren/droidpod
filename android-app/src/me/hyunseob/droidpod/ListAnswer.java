package me.hyunseob.droidpod;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * What read_list has read so far: the screens of one list, each lined up with
 * the one before ({@link ListMerge}). A row can turn out to be a wrapper of
 * rows only after more of the list was seen: a day of a chat looks like one
 * tall message while its end alone is on screen. The screens are then lined
 * up once more, with the rows in it in its place. No Android types, so that
 * it is tested on a plain JVM.
 */
final class ListAnswer {
    /** The rows and section headers, each once, in scroll order. */
    final List<ListRow> rows = new ArrayList<>();
    /** Another item came when there were max of them. */
    boolean full;
    /** A row was what the caller wants to stop at. */
    boolean stopped;
    /** The last screen showed something new or moved; and whether it had a new row. */
    boolean progress, fresh;

    private final boolean up;
    private final int max;
    private final Predicate<ListRow> stop;
    /** Between which rows others may be missing: what the one before says, and the one after. */
    final List<String[]> gaps = new ArrayList<>();

    private final List<Screen> screens = new ArrayList<>();
    private List<ListRow> prev;
    /** Views (or numbers) that came again with another row in them, in all and on the last screen, see {@link #dropTold}. */
    private final Set<Object> reused = new HashSet<>();
    private boolean reuses;
    private int items;

    ListAnswer(boolean up, int max, Predicate<ListRow> stop) {
        this.up = up;
        this.max = max;
        this.stop = stop;
    }

    /** The rows of one look, in scroll order, and what is known of them. */
    private static final class Screen {
        final List<ListRow> rows;
        /** See {@link ListMerge#JOINED}. */
        final int joint;

        Screen(List<ListRow> rows, int joint) {
            this.rows = rows;
            this.joint = joint;
        }
    }

    /** Whether screen follows on what was read before: it shares a row with it, or there is nothing to follow on. */
    boolean meets(List<ListRow> screen, boolean recycles) {
        return prev == null || prev.isEmpty() || screen.isEmpty()
                || ListMerge.find(prev, screen, recycles, false).aligned() || comesAgain(screen, recycles);
    }

    /** The same, but not when the shared row could be another one that says the same. */
    boolean surelyMeets(List<ListRow> screen, boolean recycles) {
        return prev != null && ListMerge.find(prev, screen, recycles, false).sure;
    }

    /**
     * Whether a row that was told is on screen again, other than a bar that stays. A list that got smaller, as by a
     * keyboard, shows fewer of the rows it had, and one that gets higher at its end goes back. One of them must say what
     * no other row does: a page may use its nodes again for rows that are all alike.
     */
    private boolean comesAgain(List<ListRow> screen, boolean recycles) {
        look(screen, recycles);
        List<ListRow> left = new ArrayList<>(screen);
        left.removeIf(r -> staysIn(prev, r));
        List<ListRow> all = new ArrayList<>(left);
        dropTold(left, -1, recycles, false);
        for (ListRow r : all.subList(0, all.size() - left.size())) if (isAlone(r)) return true;
        return false;
    }

    private boolean isAlone(ListRow row) {
        int same = 0;
        for (ListRow r : rows) if (r.key.equals(row.key)) same++;
        return same < 2;
    }

    private void look(List<ListRow> screen, boolean recycles) {
        reuses = false;
        for (ListRow r : screen) {
            if (!isOther(r, recycles) || staysIn(prev, r)) continue;
            reuses = true;
            reused.add(recycles ? r.number : r.view);
        }
    }

    /**
     * Takes the rows out of these that were told and come again: from the first on, as long as they come in the same order.
     * Some pages use their nodes again for other rows. There a row that says the same is no sign, so it is none once two
     * nodes were, and behind no shared row not even one on this screen.
     *
     * @param after where in the answer the shared row before them is, or -1
     */
    private void dropTold(List<ListRow> these, int after, boolean recycles, boolean take) {
        if (reused.size() > 1 || after < 0 && reuses) return;
        while (!these.isEmpty()) {
            int at = told(these.get(0), recycles);
            if (at <= after) return;
            ListRow row = these.remove(0);
            if (take) {
                row.whole = rows.get(at);
                row.whole.take(row, up);
            }
            after = at;
        }
    }

    /**
     * Takes bars and floating buttons out of the answer that come again among these new rows, to be told where they are
     * seen last. The last screen may have lacked them, and with the height of the list they change their place. Only where
     * the other new rows have views of their own: a page that uses its nodes again could have put a row into that of a bar.
     */
    private void letFloat(List<ListRow> fresh) {
        List<ListRow> floats = new ArrayList<>();
        for (ListRow r : fresh) {
            if (told(r, false) >= 0 && isAlone(r)) floats.add(r);
            else for (ListRow was : rows) if (ListMerge.isSame(was, r, false)) return;
        }
        if (floats.size() == fresh.size()) return;
        for (ListRow r : floats) if (!rows.remove(told(r, false)).header) items--;
    }

    private static boolean staysIn(List<ListRow> prev, ListRow row) {
        for (ListRow p : prev) if (stays(p, row)) return true;
        return false;
    }

    /**
     * @param screen the rows on screen, in scroll order
     * @param recycles the list reuses its views, so the same view may be another row
     * @param opens whether a row that was read as one is known to be a wrapper by now
     * @param joint how the list got here: {@code JOINED} when no row was passed for certain,
     *              {@code PASSED} when some were, whatever the rows say
     */
    void add(List<ListRow> screen, boolean recycles, Predicate<ListRow> opens, int joint) {
        boolean again = false;
        for (Screen s : screens) again |= open(s.rows, opens);
        open(screen, opens);
        screens.add(new Screen(screen, joint));
        if (!again) {
            lineUp(screens.get(screens.size() - 1), recycles);
        } else {
            rows.clear();
            gaps.clear();
            reused.clear();
            prev = null;
            items = 0;
            for (int i = 0; i < screens.size() && !full && !stopped; i++) lineUp(screens.get(i), recycles);
        }
        if (!progress) screens.remove(screens.size() - 1);
    }

    private static boolean open(List<ListRow> screen, Predicate<ListRow> opens) {
        boolean any = false;
        for (int i = screen.size() - 1; i >= 0; i--) {
            ListRow r = screen.get(i);
            if (r.parts == null || !opens.test(r)) continue;
            screen.remove(i);
            screen.addAll(i, r.parts);
            i += r.parts.size(); // one of them may have to be opened as well
            any = true;
        }
        return any;
    }

    private void lineUp(Screen screen, boolean recycles) {
        // Copies: what is lined up takes over what later screens show of it.
        List<ListRow> now = new ArrayList<>();
        for (ListRow r : screen.rows) now.add(new ListRow(r));
        List<ListRow> before = new ArrayList<>();
        int from = 0;
        progress = prev == null;
        if (prev != null) look(now, recycles);
        int shared = -1;
        boolean gap = false;
        if (prev != null && screen.joint == ListMerge.PASSED) {
            gap = !comesAgain(now, recycles);
            from = follow(now, recycles, gap);
        } else if (prev != null) {
            ListMerge.Result lined = ListMerge.lineUp(prev, now, up, recycles, screen.joint == ListMerge.JOINED);
            if (!lined.aligned()) {
                gap = screen.joint != ListMerge.JOINED && !comesAgain(now, recycles);
                from = follow(now, recycles, gap);
            }
            for (ListRow r : lined.floated) if (rows.remove(r) && !r.header) items--;
            from = Math.max(from, lined.fresh);
            if (lined.aligned()) shared = rows.indexOf(now.get(lined.fresh - 1).whole);
            before = lined.before;
            // A bar that was away for one look, or a row that came back when the list got higher at its end.
            before.removeIf(r -> isTold(r, recycles));
            progress = lined.grew || lined.moved;
            for (int i = 0; lined.grew && i < from; i++) {
                ListRow r = now.get(i).whole;
                if (!r.header && stop.test(r)) stopped = true;
            }
        }
        List<ListRow> after = new ArrayList<>(now.subList(from, now.size()));
        if (prev != null) {
            if (!gap) dropTold(after, shared, recycles, true);
            if (!recycles) letFloat(after);
        }
        before.addAll(after);
        fresh = !before.isEmpty();
        progress |= fresh;
        for (ListRow r : before) {
            if (!r.header) {
                if (items >= max) {
                    full = true;
                    break;
                }
                items++;
                if (stop.test(r)) stopped = true;
            }
            rows.add(r);
        }
        if (progress) prev = now;
    }

    /**
     * Now shares no row with the last screen. What stays where it is around the list, such as a bar, was read already
     * and counts where it is seen last.
     *
     * @param gap whether rows may lie between the two
     * @return where the new rows start
     */
    private int follow(List<ListRow> now, boolean recycles, boolean gap) {
        int from = 0, to = now.size(), end = prev.size();
        while (!recycles && from < Math.min(to - 1, end) && stays(prev.get(from), now.get(from))) from++;
        while (!recycles && to - 1 > from && end > from && stays(prev.get(end - 1), now.get(to - 1))) {
            to--;
            if (rows.remove(prev.get(--end).whole) && !prev.get(end).header) items--;
        }
        if (gap && end > 0 && from < to) gaps.add(new String[] {name(prev.get(end - 1).whole), name(now.get(from))});
        return from;
    }

    /** Whether row, which stands above one that came again, is in the answer already. That takes over what it shows in addition. */
    private boolean isTold(ListRow row, boolean recycles) {
        int at = told(row, recycles);
        if (at < 0 || reused.size() > 1 && !rows.get(at).key.equals(row.key)) return false;
        row.whole = rows.get(at);
        row.whole.take(row, up);
        return true;
    }

    private int told(ListRow row, boolean recycles) {
        for (int i = 0; i < rows.size(); i++) if (ListMerge.isOne(rows.get(i), row, recycles)) return i;
        return -1;
    }

    /** Whether the view (or number) of row belonged to one that says something else. */
    private boolean isOther(ListRow row, boolean recycles) {
        boolean other = false;
        for (ListRow r : rows) {
            if (!ListMerge.isSame(r, row, recycles)) continue;
            if (ListMerge.isOne(r, row, recycles)) return false;
            other = true;
        }
        return other;
    }

    private static boolean stays(ListRow before, ListRow now) {
        return before.view != null && before.view.equals(now.view) && ListMerge.sticks(before, now);
    }

    private static String name(ListRow r) {
        List<String> labels = r.labels();
        return labels.isEmpty() ? "" : labels.get(0);
    }
}
