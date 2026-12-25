package me.hyunseob.droidpod;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.IntPredicate;

/**
 * Lines up two successive screens of a scrolling list, so read_list returns
 * each row once. It works on row keys (what a row shows, not where), with no
 * Android types, so it is tested on a plain JVM.
 *
 * <p>The rows still visible after a scroll are a run at the end of the
 * previous screen and at the start of the next one. Matching that run by
 * position, rather than dropping every key seen before, keeps rows that
 * merely repeat a short text ("OK", "1", a date) further down the list.
 * A little slack on both edges allows for a sticky header at the top of the
 * new screen and for a row cut off at the bottom of the old one.
 *
 * <p>A row at the edge of the list may be cut off and show only some of its
 * labels, so there a part of a row counts as that row ({@link #lineUp}).
 *
 * <p>Both lists are in scroll order: top to bottom when scrolling down. The
 * caller reverses them when scrolling up.
 */
final class ListMerge {
    /** Rows at either edge that may be ignored while lining the screens up. */
    static final int EDGE_SLACK = 2;
    /**
     * The shortest shared run that may follow ignored leading rows of the new
     * screen. Those rows are dropped as a sticky header, so a single shared
     * row is not enough evidence: in [A, OK] then [B, OK, C], the one "OK"
     * may be another row, and B is new.
     */
    static final int MIN_RUN_AFTER_HEADER = 2;

    /**
     * How the list got from one screen to the next, the worst last: what lay at its edge, or what follows on it, is
     * still in view; nobody can tell; or rows were passed.
     */
    static final int JOINED = 0, UNKNOWN = 1, PASSED = 2;

    private ListMerge() {}

    /** Where the new rows of a screen start. */
    static final class Result {
        /** Index into next of the first row not on the previous screen. */
        final int fresh;
        /** Length of the run the two screens share; 0 when they share nothing. */
        final int overlap;
        /** A row known from before showed more of itself (lineUp only). */
        boolean grew;
        /** One of the shared rows says what no other row on these screens does. */
        boolean sure;
        /** None of the shared rows looks as it did where it did (lineUp only). */
        boolean moved;
        /** Reported rows behind that run in prev that are among the new rows of next: they float along (lineUp only). */
        final List<ListRow> floated = new ArrayList<>();
        /** Rows of next before that run that were not on the previous screen: new ones, above what came again. */
        final List<ListRow> before = new ArrayList<>();
        /** Where that run ends in prev. */
        private final int prevEnd;

        Result(int fresh, int overlap, int prevEnd) {
            this.fresh = fresh;
            this.overlap = overlap;
            this.prevEnd = prevEnd;
        }

        /** The two screens share a run of rows. */
        boolean aligned() {
            return overlap > 0;
        }
    }

    /**
     * Finds the run of rows that ends the previous screen and starts the next
     * one. A clean alignment (no edge rows ignored) is taken whenever one
     * exists, the longest if several do; only then are up to
     * {@link #EDGE_SLACK} leading rows of next (a sticky header) or trailing
     * rows of prev (a row cut off) ignored, fewest first. Preferring the
     * least slack keeps a list whose rows repeat in a pattern from lining up
     * on a longer but wrong run. Ignoring leading rows of next drops them, so
     * it needs a run of at least {@link #MIN_RUN_AFTER_HEADER}; ignoring
     * trailing rows of prev loses nothing. With no shared run every row of
     * next is new: a row read twice is better than a row lost.
     */
    static Result merge(List<String> prev, List<String> next) {
        return align(prev.size(), next.size(), (p, n) -> prev.get(p).equals(next.get(n)) ? SAME : OTHER, 1, 2 * EDGE_SLACK, n -> true);
    }

    /**
     * The same for rows read from the screen. At the edges of the list a row
     * matches a glimpse that shows a part of it, or of which it shows a part.
     * A run needs one row that shows the same on both screens, or a part of it in the same view; only when there
     * is none, as in a list hardly higher than one row, do parts alone count.
     * Each shared row of next is then tied to the reported row it belongs to
     * ({@link ListRow#whole}), which takes over what it shows in addition.
     *
     * <p>Rows that show the same at the same place on both screens while the
     * others moved are headers that stick to the edge; the other rows line up
     * without them. One at the end of the previous screen that comes again
     * further on, the date above a chat that is read upwards, is reported
     * where it is seen last ({@link Result#floated}).
     *
     * @param recycles the list reuses its views, so the same view may be another row
     * @param told the list is known to tell its rows apart, see {@link #toldApart}
     */
    static Result lineUp(List<ListRow> prev, List<ListRow> next, boolean up, boolean recycles, boolean told) {
        Result r = find(prev, next, recycles, told);
        r.moved = r.aligned();
        for (int i = 1; i <= r.overlap; i++) {
            ListRow row = next.get(r.fresh - i);
            ListRow before = prev.get(r.prevEnd - i);
            if (sticks(before, row)) r.moved = false;
            row.whole = before.whole;
            r.grew |= row.whole.take(row, up);
        }
        if (!r.aligned() || r.overlap == 1 && !tells(next.get(r.fresh - 1))
                && !isSame(prev.get(r.prevEnd - 1), next.get(r.fresh - 1), recycles)) return r;
        for (ListRow last : prev.subList(r.prevEnd, prev.size())) {
            for (ListRow row : next.subList(r.fresh, next.size())) {
                if (!last.key.equals(row.key)) continue;
                r.floated.add(last.whole);
                break;
            }
        }
        return r;
    }

    /** Where the new rows of next start; changes nothing. */
    static Result find(List<ListRow> prev, List<ListRow> next, boolean recycles, boolean told) {
        Set<String> alike = alike(prev, next);
        boolean apart = toldApart(prev, next, recycles, told);
        Result r = find(prev, next, recycles, told, apart ? alike : Collections.emptySet());
        if (told && follows(prev, next, r)) return new Result(0, 0, 0);
        if (!told || apart) return r;
        // No view came again: the list has others at each look, or the screens share no row. What several say is no sign of
        // the first, and neither is one row alone: a row told twice is better than a row lost.
        if (r.aligned() && !r.sure) r = find(prev, next, recycles, told, alike);
        return r.overlap == 1 && !isSameTwin(prev.get(r.prevEnd - 1), next.get(r.fresh - 1), recycles) ? new Result(0, 0, 0) : r;
    }

    /**
     * Whether next goes on with the number right behind the last of prev: the two met between rows that
     * say the same. Not when one of them has its number, its place or its view still: rows that come in front of the list
     * while it is read shift the numbers, and a list in it may number its rows from the start again.
     */
    private static boolean follows(List<ListRow> prev, List<ListRow> next, Result r) {
        if (!r.aligned()) return false;
        for (int i = 1; i <= r.overlap; i++) {
            ListRow p = prev.get(r.prevEnd - i), n = next.get(r.fresh - i);
            if (p.number != null && p.number.equals(n.number) || p.place != null && p.place.equals(n.place) || p.view != null && p.view.equals(n.view)) return false;
        }
        for (ListRow last : prev.subList(r.prevEnd - 1, prev.size())) {
            for (ListRow first : next.subList(0, r.fresh - r.overlap + 1)) {
                if (last.number != null && first.number != null && line(first.number) == line(last.number) + 1) return true;
            }
        }
        return false;
    }

    /** The row of a number, which may be one of row and column. */
    private static int line(Object number) {
        return (Integer) (number instanceof List ? ((List<?>) number).get(0) : number);
    }

    private static Result find(List<ListRow> prev, List<ListRow> next, boolean recycles, boolean told, Set<String> twins) {
        Match match = (p, n) -> {
            if (told && isElsewhere(prev, next, prev.get(p), next.get(n))) return OTHER;
            boolean same = isSame(prev.get(p), next.get(n), recycles);
            int m = !same && twins.contains(prev.get(p).key) && !isSameTwin(prev.get(p), next.get(n), recycles) ? OTHER : compare(prev.get(p), next.get(n), recycles, told);
            return same && m != OTHER ? KNOWN : m;
        };
        int few = Math.min(prev.size(), next.size());
        int lead = 0, ends = 0;
        while (lead < Math.min(EDGE_SLACK, few) && sticks(prev.get(lead), next.get(lead)) && match.of(lead, lead) >= SAME) lead++;
        while (ends < Math.min(EDGE_SLACK, few - lead) && sticks(prev.get(prev.size() - 1 - ends), next.get(next.size() - 1 - ends))
                && match.of(prev.size() - 1 - ends, next.size() - 1 - ends) >= SAME) ends++;
        int from = lead, to = prev.size() - ends;
        Result r = align(prev.size(), next.size(), match, 1, 0, n -> false);
        // What is ignored at the start should have been there before. A run after new rows is taken only when there is no other.
        IntPredicate known = n -> isKnown(prev, next.get(n), n, match);
        for (int pass = 0; pass < 4 && !r.aligned(); pass++) {
            IntPredicate skips = pass < 2 ? known : n -> true;
            int minSame = 1 - pass % 2;
            if (lead + ends > 0) {
                r = align(to, next.size() - from, (p, n) -> match.of(p, n + from), minSame, 2 * EDGE_SLACK, n -> skips.test(n + from));
                if (r.aligned()) r = new Result(r.fresh + from, r.overlap, r.prevEnd);
                if (r.overlap == 1 && r.fresh > 1 && !tells(next.get(r.fresh - 1))
                        && !isSame(prev.get(r.prevEnd - 1), next.get(r.fresh - 1), recycles)) r = new Result(0, 0, 0);
            }
            if (!r.aligned()) r = align(prev.size(), next.size(), match, minSame, 2 * EDGE_SLACK, skips);
        }
        for (int n = 0; n < r.fresh - r.overlap; n++) if (!known.test(n)) r.before.add(next.get(n));
        for (int i = 1; i <= r.overlap && !r.sure; i++) {
            String key = next.get(r.fresh - i).key;
            r.sure = match.of(r.prevEnd - i, r.fresh - i) >= SAME && once(prev, key) && once(next, key);
        }
        return r;
    }

    /**
     * Whether p and n are two rows, whatever they say: one of them is on both screens, in the view it had. Only where no
     * number tells.
     */
    private static boolean isElsewhere(List<ListRow> prev, List<ListRow> next, ListRow p, ListRow n) {
        if (p.number != null || n.number != null || p.view == null || n.view == null || p.view.equals(n.view)) return false;
        for (ListRow r : next) if (p.view.equals(r.view) && saysSame(p, r)) return true;
        for (ListRow r : prev) if (n.view.equals(r.view) && saysSame(r, n)) return true;
        return false;
    }

    /** Whether a row was on the previous screen, or stands where the same view said something else: a header that changes. */
    private static boolean isKnown(List<ListRow> prev, ListRow row, int at, Match match) {
        for (int p = 0; p < prev.size(); p++) {
            ListRow was = prev.get(p);
            if (match.of(p, at) != OTHER || was.view != null && was.view.equals(row.view) && stands(was, row)) return true;
        }
        return false;
    }

    private static boolean once(List<ListRow> rows, String key) {
        int n = 0;
        for (ListRow r : rows) if (r.key.equals(key)) n++;
        return n == 1;
    }

    /** What several rows of one screen say. */
    private static Set<String> alike(List<ListRow> prev, List<ListRow> next) {
        Set<String> alike = new HashSet<>();
        for (List<ListRow> screen : Arrays.asList(prev, next)) {
            Set<String> once = new HashSet<>();
            for (ListRow r : screen) if (!once.add(r.key)) alike.add(r.key);
        }
        return alike;
    }

    /**
     * Whether the list tells rows that say the same apart otherwise: by their number, or by their views where it uses none
     * again. That a row with such a text comes on the next screen means nothing then.
     *
     * @param told it is known to do so; otherwise one row that is the same on both screens has to show it, and always in
     *             a list that says it has rows but numbers none
     */
    private static boolean toldApart(List<ListRow> prev, List<ListRow> next, boolean recycles, boolean told) {
        boolean numbers = false;
        for (List<ListRow> screen : Arrays.asList(prev, next)) for (ListRow r : screen) numbers |= r.number != null;
        if (told && (numbers || !recycles)) return true;
        for (ListRow p : prev) {
            for (ListRow n : next) if (p.key.equals(n.key) && isSame(p, n, recycles) || told && isSameTwin(p, n, recycles) && saysSame(p, n)) return true;
        }
        return false;
    }

    /** The same for two that say the same, in a list that numbers no rows: while a row stays on screen, it keeps its view. */
    private static boolean isSameTwin(ListRow p, ListRow n, boolean recycles) {
        return recycles && p.number == null && n.number == null && p.view != null && p.view.equals(n.view);
    }

    static boolean isSame(ListRow p, ListRow n, boolean recycles) {
        return recycles ? p.number != null && p.number.equals(n.number) : p.view != null && p.view.equals(n.view);
    }

    /** Whether two glimpses are of one row: its view or number tells, and neither says what the other could not. */
    static boolean isOne(ListRow p, ListRow n, boolean recycles) {
        return isSame(p, n, recycles) && saysSame(p, n);
    }

    private static boolean saysSame(ListRow p, ListRow n) {
        return p.key.equals(n.key) || ListRow.holds(p.whole.labels(), n.labels()) || ListRow.holds(n.labels(), p.whole.labels());
    }

    /** The same at the same place, but for a few pixels: a page scrolls by fractions of them. */
    static boolean sticks(ListRow before, ListRow now) {
        return stands(before, now) && before.key.equals(now.key);
    }

    private static boolean stands(ListRow before, ListRow now) {
        for (int i = 0; i < 4; i++) if (Math.abs(before.bounds[i] - now.bounds[i]) > 4) return false;
        return true;
    }

    /** Whether a row is one of a kind: a short text like "OK" can be another row that says the same. */
    private static boolean tells(ListRow row) {
        return row.labels().size() > 1;
    }

    private static final int OTHER = 0;
    private static final int PART = 1;
    private static final int SAME = 2;
    /** One and the same, whatever it says: its view or its number tells. */
    private static final int KNOWN = 3;

    private interface Match {
        /** How row p of the previous screen and row n of the next one relate: OTHER, PART, SAME or KNOWN. */
        int of(int p, int n);
    }

    private static int compare(ListRow p, ListRow n, boolean recycles, boolean told) {
        if (p.key.equals(n.key)) return SAME;
        if (p.header != n.header) return OTHER;
        List<String> known = p.whole.labels();
        List<String> now = n.labels();
        // The one that shows less has to be cut off, or it is another row. In the same view it is no other one.
        if ((n.atStart || n.atEnd) && known.containsAll(now)
                || (p.atStart || p.atEnd) && now.containsAll(known)) return p.view != null && p.view.equals(n.view) ? SAME : PART;
        // One view seen at its start and then further on: higher than the list, or cut off between two labels.
        // Where views are used again, its place tells that it is still the same row, or that the list is known to have
        // gone on without a gap: a row keeps its view while it stays on screen.
        return p.atEnd && n.atStart && p.view != null && p.view.equals(n.view)
                && (!recycles || (p.place == null ? told && n.place == null : p.place.equals(n.place))
                || !Collections.disjoint(known, now)) ? PART : OTHER;
    }

    /**
     * @param minSame how many rows of a run must be SAME. Without any, no edge row is ignored.
     * @param slack how many edge rows of both screens together may be ignored
     * @param skips which rows of next may be
     */
    private static Result align(int prev, int next, Match match, int minSame, int slack, IntPredicate skips) {
        if (prev == 0 || next == 0) return new Result(0, 0, 0);
        int most = 0;
        while (most < EDGE_SLACK && most < next && skips.test(most)) most++;
        for (int cost = 0; cost <= (minSame == 0 ? 0 : slack); cost++) {
            int bestLen = 0;
            int bestSkip = 0;
            for (int skip = Math.min(cost, most); skip >= 0; skip--) {
                int tail = cost - skip;
                if (tail > EDGE_SLACK || skip >= next || tail >= prev) continue;
                int end = prev - tail;
                // The longest run prev[end-len, end) == next[skip, skip+len).
                int minLen = skip > 0 && match.of(end - 1, skip) != KNOWN ? MIN_RUN_AFTER_HEADER : 1;
                for (int len = Math.min(end, next - skip); len > bestLen && len >= minLen; len--) {
                    if (runMatches(match, end - len, skip, len, minSame)) {
                        bestLen = len;
                        bestSkip = skip;
                        break;
                    }
                }
            }
            if (bestLen > 0) return new Result(bestSkip + bestLen, bestLen, prev - (cost - bestSkip));
        }
        return new Result(0, 0, 0);
    }

    private static boolean runMatches(Match match, int pFrom, int nFrom, int len, int minSame) {
        int same = 0;
        for (int i = 0; i < len; i++) {
            int m = match.of(pFrom + i, nFrom + i);
            if (m == OTHER) return false;
            if (m >= SAME) same++;
        }
        return same >= minSame;
    }

    /** The key a row is compared by: what it shows, not where it is. */
    static String key(String text, String desc, String resId, String cls) {
        return text + '\u0001' + desc + '\u0001' + resId + '\u0001' + cls;
    }
}
