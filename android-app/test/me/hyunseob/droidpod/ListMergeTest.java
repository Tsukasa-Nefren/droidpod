package me.hyunseob.droidpod;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** The sliding-window merge read_list uses to return each row once. */
final class ListMergeTest {
    static void run() {
        plainOverlap();
        repeatedShortTextsAreKept();
        singleRepeatAfterNewRowKeepsIt();
        stickyHeaderAndCutOffRow();
        noOverlapMeansAllNew();
        sameScreenMeansNothingNew();
        scrollingUp();
        wholeListOnce();
        lowListKeepsEachRowOnce();
        cutRowsAtTheEdges();
        rowHigherThanTheList();
        highRowsBetweenBars();
        rowsThatSayTheSame();
        numberedTwinsOnBothSidesOfAnEdge();
        numbersThatShiftOrStartAgain();
        aRowCutBetweenItsLabels();
        aViewOnBothScreensTells();
        twinsInAListWithoutNumbers();
        listsWithoutNumbersAtRandom();
        rowsAreMissing();
        theListChangesItsHeight();
        aNoteComesUpInASmallerList();
        readWhileTheKeyboardGoes();
        aCutRowComesBackAboveTheEnd();
        aPageUsesItsNodesAgain();
        aBarIsToldOnceWhereItIsSeenLast();
        wrapperOpenedLater();
        highPostsWithTheSameButtons();
        stickyHeaderReadUpwards();
        stickyHeaderReadDownwards();
        repeatedLabelsInOneRow();
        wrapperSeenInParts();
        cellsThatComeAndGo();
    }

    /** A table of a page says a whole row in one text and its cells as well, but leaves out the last cell on some screens. */
    private static void cellsThatComeAndGo() {
        for (boolean recycles : new boolean[] {false, true}) {
            List<List<ListRow>> screens = new ArrayList<>();
            for (int first = 1; first <= 4; first++) {
                ListRow[] rows = new ListRow[3];
                for (int i = 0; i < 3; i++) {
                    int n = first + i;
                    String all = n + " Player " + n + " $" + n * 7;
                    rows[i] = first % 2 == 0 ? new ListRow(true, l(all, "" + n, "Player " + n, "$" + n * 7), l("Player " + n), "", "View", 0, 10 + 25 * i, 100, 35 + 25 * i)
                            : new ListRow(true, l(all, "" + n, "Player " + n), l(), "", "View", 0, 10 + 25 * i, 100, 35 + 25 * i);
                }
                screens.add(screen(rows));
            }
            List<ListRow> read = read(false, recycles, screens);
            Check.eq(6, read.size(), "each row once");
            Check.eq("2 Player 2 $14 | 2 | Player 2 | $14", read.get(1).text(), "with the cell that came later");
        }
        // What the first text only contains as a part of a word is no cell of it.
        Check.that(!new ListRow(true, l("Order 15", "5"), l(), "", "View", 0, 0, 9, 9).key.equals(new ListRow(true, l("Order 15", "1"), l(), "", "View", 0, 0, 9, 9).key), "two rows");
        // A card whose name happens to hold what tells it from the next one. The name is not the row's own text.
        ListRow white = row(0, 9, "", "Cable black white", "white", "$5"), black = row(0, 9, "", "Cable black white", "black", "$5");
        Check.that(!white.key.equals(black.key) && !new ListRow(white).key.equals(new ListRow(black).key), "two cards");
        Check.that(!row(0, 9, "", "Anna", "Hi").key.equals(row(0, 9, "", "Anna", "Bye").key), "two messages");
    }

    private static List<String> l(String... s) {
        return new ArrayList<>(Arrays.asList(s));
    }

    private static void plainOverlap() {
        ListMerge.Result r = ListMerge.merge(l("a", "b", "c", "d"), l("c", "d", "e", "f"));
        Check.eq(2, r.fresh, "new rows start after the shared run");
        Check.eq(2, r.overlap, "two rows shared");
        Check.that(r.aligned(), "aligned");
    }

    private static void repeatedShortTextsAreKept() {
        // "OK" was on the last screen, and a new row further down says "OK" too.
        ListMerge.Result r = ListMerge.merge(l("x", "OK", "y", "z"), l("y", "z", "OK", "w"));
        Check.eq(2, r.fresh, "the new OK row is kept");
        // Repeats inside the overlap pick the longest run, not the first hit.
        r = ListMerge.merge(l("1", "2", "1", "2"), l("1", "2", "1", "2", "3"));
        Check.eq(4, r.fresh, "the longest shared run wins");
    }

    /**
     * [A, OK] then [B, OK, C]: lining up on the lone "OK" would drop B as a
     * sticky header. One shared row is not enough for that: B is kept.
     */
    private static void singleRepeatAfterNewRowKeepsIt() {
        ListMerge.Result r = ListMerge.merge(l("A", "OK"), l("B", "OK", "C"));
        Check.eq(0, r.fresh, "B is new, not a header (down)");
        r = ListMerge.merge(l("x", "A", "OK"), l("B", "OK", "C", "D"));
        Check.eq(0, r.fresh, "B is new with a longer previous screen");
        // Scrolling up: the screens are reversed by the caller.
        List<String> prev = l("OK", "A");
        List<String> next = l("C", "OK", "B");
        Collections.reverse(prev);
        Collections.reverse(next);
        r = ListMerge.merge(prev, next);
        Check.eq(0, r.fresh, "B is new (up)");
        Check.eq("B", next.get(r.fresh), "and comes first");
        // A real sticky header still lines up on two shared rows.
        r = ListMerge.merge(l("a", "b", "OK", "d"), l("HEADER", "OK", "d", "e"));
        Check.eq(3, r.fresh, "a header before two shared rows is still skipped");
    }

    private static void stickyHeaderAndCutOffRow() {
        ListMerge.Result r = ListMerge.merge(l("a", "b", "c", "d"), l("HEADER", "c", "d", "e"));
        Check.eq(3, r.fresh, "a sticky header at the top is skipped");
        r = ListMerge.merge(l("a", "b", "c", "d-partial"), l("c", "d", "e"));
        Check.eq(1, r.fresh, "a row cut off at the bottom of the old screen comes back whole");
    }

    private static void noOverlapMeansAllNew() {
        ListMerge.Result r = ListMerge.merge(l("a", "b"), l("x", "y"));
        Check.eq(0, r.fresh, "nothing shared: every row is new");
        Check.that(!r.aligned(), "not aligned");
        Check.eq(0, ListMerge.merge(l(), l("x")).fresh, "empty previous screen");
    }

    private static void sameScreenMeansNothingNew() {
        ListMerge.Result r = ListMerge.merge(l("a", "b", "c"), l("a", "b", "c"));
        Check.eq(3, r.fresh, "the same screen again: nothing new");
    }

    private static void scrollingUp() {
        // On screen top-to-bottom; scrolling up reveals rows above. The caller reverses both.
        List<String> prev = l("e", "f", "g");
        List<String> next = l("c", "d", "e", "f");
        Collections.reverse(prev);
        Collections.reverse(next);
        ListMerge.Result r = ListMerge.merge(prev, next);
        Check.eq(2, r.fresh, "scrolling up: d and c are new");
        Check.eq("d", next.get(r.fresh), "nearest row first");
    }

    private static void wholeListOnce() {
        // A list of 30 rows with many repeats, seen 6 at a time, scrolled 4 rows per step.
        List<String> rows = new ArrayList<>();
        for (int i = 0; i < 30; i++) rows.add(i % 7 == 0 ? "Today" : "row" + (i % 5));
        List<String> out = new ArrayList<>();
        List<String> prev = null;
        for (int top = 0; ; top += 4) {
            int end = Math.min(top + 6, rows.size());
            List<String> screen = new ArrayList<>(rows.subList(Math.max(0, end - 6), end));
            if (prev == null) {
                out.addAll(screen);
            } else {
                ListMerge.Result r = ListMerge.merge(prev, screen);
                out.addAll(screen.subList(r.fresh, screen.size()));
            }
            prev = screen;
            if (end == rows.size()) break;
        }
        Check.eq(rows, out, "each row once, repeats kept");
    }

    /** A row at [top, bottom] on a list that shows [0, 100], as the service marks it. */
    private static ListRow row(int top, int bottom, String desc, String... texts) {
        ListRow r = new ListRow(l(texts), desc.isEmpty() ? l() : l(desc), "", "View", 0, top, 100, bottom);
        r.atStart = top <= 0;
        r.atEnd = bottom >= 100;
        return r;
    }

    private static List<ListRow> screen(ListRow... rows) {
        return new ArrayList<>(Arrays.asList(rows));
    }

    /** What read_list keeps of these screens. */
    private static List<ListRow> read(boolean up, boolean recycles, List<List<ListRow>> screens) {
        List<ListRow> all = new ArrayList<>();
        List<ListRow> prev = null;
        for (List<ListRow> now : screens) {
            int from = prev == null ? 0 : ListMerge.lineUp(prev, now, up, recycles, false).fresh;
            all.addAll(now.subList(from, now.size()));
            prev = now;
        }
        return all;
    }

    private static List<String> texts(List<ListRow> rows) {
        List<String> out = new ArrayList<>();
        for (ListRow r : rows) out.add(r.text());
        return out;
    }

    /** A row that may be a wrapper of the rows parts. */
    private static ListRow holder(ListRow r, ListRow... parts) {
        r.parts = screen(parts);
        return r;
    }

    private static List<String> answer(boolean up, int max, int openFrom, List<List<ListRow>> screens) {
        ListAnswer answer = new ListAnswer(up, max, r -> false);
        for (int i = 0; i < screens.size(); i++) {
            int now = i;
            answer.add(screens.get(i), false, r -> now >= openFrom, ListMerge.UNKNOWN);
        }
        if (up) java.util.Collections.reverse(answer.rows);
        return texts(answer.rows);
    }

    private static void wrapperSeenInParts() {
        Check.eq(l("About Mary", "Note | ring twice"), answer(false, 9, 2, Arrays.asList(
                screen(holder(row(20, 100, "", "About Mary"), row(20, 100, "", "About Mary"))),
                screen(holder(row(0, 100, "", "About Mary", "Note"), row(0, 60, "", "About Mary"), row(60, 100, "", "Note"))),
                screen(row(0, 100, "", "Note", "ring twice")))), "the note is returned once, whole");
        Check.eq(l("Photo", "Note", "Mail"), answer(false, 9, 1, Arrays.asList(
                screen(holder(row(0, 100, "", "Photo", "Note"), row(0, 50, "", "Photo"), row(50, 100, "", "Note"))),
                screen(holder(row(0, 100, "", "Note", "Mail"), row(0, 50, "", "Note"), row(50, 100, "", "Mail"))))),
                "what the parts no longer show stays");
        // A heading and the list it is over in one: both are opened, and the first screen has two rows and not one.
        Check.eq(l("All", "OK", "OK", "OK"), answer(false, 9, 1, Arrays.asList(
                screen(holder(row(0, 100, "", "All", "OK", "OK"), seen(row(0, 20, "", "All"), "all"),
                        holder(seen(row(20, 100, "", "OK", "OK"), "list"), seen(row(20, 60, "", "OK"), "1"), seen(row(60, 100, "", "OK"), "2")))),
                screen(seen(row(0, 40, "", "OK"), "1"), seen(row(40, 80, "", "OK"), "2"), seen(row(80, 100, "", "OK"), "3")))),
                "a wrapper in a wrapper");
    }

    /** The card of a contact under a big photo, 94 px high, as Contacts showed it scroll by scroll. */
    private static void lowListKeepsEachRowOnce() {
        String phone = "Call Mobile 010-5550-0142 | Text 010-5550-0142";
        String mail = "Email Work mina@example.com";
        List<ListRow> all = read(false, false, Arrays.asList(
                screen(row(32, 100, phone, "010-5550-0142")),
                screen(row(0, 100, phone, "010-5550-0142", "Mobile")),
                screen(row(0, 66, phone, "Mobile"), row(69, 100, mail)),
                screen(row(0, 100, mail, "mina@example.com", "Work")),
                screen(row(0, 100, mail, "Work")),
                screen(row(0, 4, mail), row(36, 100, "", "About Mina")),
                screen(row(0, 100, "", "About Mina")),
                screen(row(0, 100, "", "Note")),
                screen(row(0, 100, "", "Note", "ring twice")),
                screen(row(0, 62, "", "ring twice"))));
        Check.eq(l("010-5550-0142 | Mobile", "mina@example.com | Work", "About Mina", "Note | ring twice"),
                texts(all), "each row once, with all it showed");
    }

    private static void cutRowsAtTheEdges() {
        List<ListRow> all = read(false, true, Arrays.asList(
                screen(row(5, 40, "", "Ann", "Hi"), row(40, 75, "", "Bob", "Yes"), row(75, 100, "", "Cem")),
                screen(row(0, 30, "", "Yes"), row(30, 65, "", "Cem", "No"), row(65, 100, "", "Dia", "OK"))));
        Check.eq(l("Ann | Hi", "Bob | Yes", "Cem | No", "Dia | OK"), texts(all), "a cut row and its whole are one");

        all = read(true, true, Arrays.asList(
                screen(row(60, 95, "", "Dia", "OK"), row(25, 60, "", "Cem", "No"), row(0, 25, "", "Yes")),
                screen(row(75, 100, "", "Cem"), row(40, 75, "", "Bob", "Yes"), row(5, 40, "", "Ann", "Hi"))));
        // For "up" the edges change places.
        Check.eq(l("Dia | OK", "Cem | No", "Bob | Yes", "Ann | Hi"), texts(all), "the same upwards");

        // A letter floating over the list is part of the last row's labels, but not that row.
        all = read(false, true, Arrays.asList(
                screen(row(0, 30, "", "B", "Bob"), row(30, 65, "", "C", "Cem"), row(65, 100, "", "D", "Dia")),
                screen(row(0, 10, "", "D"), row(5, 40, "", "C", "Cem"), row(40, 75, "", "D", "Dia"),
                        row(75, 100, "", "E", "Eva"))));
        Check.eq(l("B | Bob", "C | Cem", "D | Dia", "E | Eva"), texts(all), "lined up on whole rows first");

        // Away from the edges nothing is cut off: a row that shows less is another row.
        ListMerge.Result r = ListMerge.lineUp(screen(row(10, 40, "", "Ann", "OK")), screen(row(20, 50, "", "OK")),
                false, true, false);
        Check.eq(0, r.fresh, "another row");

        // Cards with a gap between them, scrolled by exactly one page: the last one was whole, so the next is no more of it.
        all = read(false, true, Arrays.asList(
                screen(row(10, 40, "", "Ann", "Hi"), row(60, 90, "", "OK")),
                screen(row(0, 30, "", "OK", "10:31"), row(50, 80, "", "Cem", "No"))));
        Check.eq(l("Ann | Hi", "OK", "OK | 10:31", "Cem | No"), texts(all), "a whole row does not grow");
        // Nor is a whole row a part of the one before.
        all = read(false, true, Arrays.asList(
                screen(row(0, 40, "", "Ann", "Hi"), row(60, 100, "", "OK", "10:31")),
                screen(row(10, 40, "", "OK"), row(50, 80, "", "Cem", "No"))));
        Check.eq(l("Ann | Hi", "OK | 10:31", "OK", "Cem | No"), texts(all), "a whole row is no part");
    }

    private static void rowHigherThanTheList() {
        ListRow top = row(0, 100, "", "Terms", "First part");
        ListRow rest = row(0, 100, "", "Second part");
        top.view = rest.view = "the view";
        List<ListRow> all = read(false, false, Arrays.asList(screen(top), screen(rest)));
        Check.eq(l("Terms | First part | Second part"), texts(all), "one view, one row");

        // A list that reuses its views shows the next row in the same one.
        top = row(0, 100, "", "Ann", "Hi");
        rest = row(0, 100, "", "Bob", "Yes");
        top.view = rest.view = "the view";
        Check.eq(l("Ann | Hi", "Bob | Yes"), texts(read(false, true, Arrays.asList(screen(top), screen(rest)))),
                "the same view, another row");

        // Cut off between its two labels on both screens: one row, as the list says it is the same place.
        top = row(80, 100, "", "Display");
        rest = row(0, 20, "", "Dark theme");
        top.view = rest.view = "the view";
        top.place = rest.place = "7";
        Check.eq(l("Display | Dark theme"), texts(read(false, true, Arrays.asList(screen(top), screen(rest)))), "one row");
        top = row(80, 100, "", "Dark theme");
        rest = row(0, 20, "", "Display");
        top.view = rest.view = "the view";
        top.place = "7";
        rest.place = "8";
        Check.eq(2, read(false, true, Arrays.asList(screen(top), screen(rest))).size(), "another place, another row");

        ListMerge.Result r = ListMerge.lineUp(screen(row(0, 60, "", "Ann")), screen(row(0, 60, "", "Ann")), false, true, false);
        Check.that(!r.moved && !r.grew, "the same screen: no progress");
        r = ListMerge.lineUp(screen(row(5, 60, "", "Ann")), screen(row(0, 40, "", "Ann")), false, true, false);
        Check.that(r.moved && r.fresh == 1, "nothing new, but it moved");
    }

    private static ListRow seen(ListRow r, String view) {
        r.view = view;
        return r;
    }

    private static ListRow numbered(ListRow r, int number) {
        r.place = r.number = number;
        return r;
    }

    /** Bars of a page and two rows higher than its view, of which one screen in between shows no label at all. */
    private static void highRowsBetweenBars() {
        for (int joint : new int[] {ListMerge.JOINED, ListMerge.UNKNOWN}) {
            ListAnswer a = new ListAnswer(false, 99, r -> false);
            a.add(bars(seen(row(0, 30, "", "Foot of 2"), "2"), seen(row(35, 100, "", "Row 3", "9 EUR"), "3")), false, r -> false, joint);
            // The bars of a page that scrolls by fractions of a pixel stand a little higher or lower each time.
            List<ListRow> none = bars();
            for (ListRow r : none) for (int i = 1; i < 4; i += 2) r.bounds[i] += 3;
            a.add(none, false, r -> false, joint);
            Check.that(!a.progress && a.meets(bars(seen(row(0, 90, "", "Foot of 3"), "3")), false), "nothing new, the same list");
            a.add(bars(seen(row(0, 90, "", "Foot of 3"), "3"), seen(row(95, 100, "", "Row 4", "12 EUR"), "4")), false, r -> false, joint);
            Check.eq(l("Top", "Foot of 2", "Row 3 | 9 EUR | Foot of 3", "Row 4 | 12 EUR", "Chat", "Buy"), texts(a.rows), "one view, one row");
            Check.eq(0, a.gaps.size(), "nothing missing");
            // Read while the page was being drawn: one bar is not back yet, the others stand elsewhere.
            List<ListRow> soon = bars(seen(row(0, 40, "", "Foot of 3"), "3"), seen(row(45, 100, "", "Row 4", "12 EUR"), "4"));
            soon.remove(0);
            for (ListRow r : soon.subList(2, 4)) for (int i = 1; i < 4; i += 2) r.bounds[i] -= 30;
            a.add(soon, false, r -> false, joint);
            a.add(bars(seen(row(0, 70, "", "Foot of 4"), "4"), seen(row(75, 100, "", "Row 5", "15 EUR"), "5")), false, r -> false, joint);
            Check.eq(l("Top", "Foot of 2", "Row 3 | 9 EUR | Foot of 3", "Row 4 | 12 EUR | Foot of 4", "Row 5 | 15 EUR", "Chat", "Buy"),
                    texts(a.rows), "the bars once");
        }
        // The same at the first of the two rows: neither is taken for a header above the bars, which nobody would hear of.
        ListAnswer a = new ListAnswer(false, 99, r -> false);
        a.add(bars(seen(row(0, 30, "", "Foot of 2"), "2"), seen(row(35, 100, "", "Row 3", "9 EUR"), "3")), false, r -> false, ListMerge.JOINED);
        List<ListRow> soon = bars(seen(row(0, 80, "", "Foot of 3"), "3"), seen(row(85, 100, "", "Row 4", "12 EUR"), "4"));
        soon.remove(0);
        for (ListRow r : soon.subList(2, 4)) for (int i = 1; i < 4; i += 2) r.bounds[i] -= 40;
        a.add(soon, false, r -> false, ListMerge.JOINED);
        Check.eq(l("Top", "Foot of 2", "Row 3 | 9 EUR | Foot of 3", "Row 4 | 12 EUR", "Chat", "Buy"), texts(a.rows), "both rows");
        // A header that nobody has seen is told of, where one that was there before is not told again.
        a = new ListAnswer(false, 99, r -> false);
        a.add(screen(row(0, 50, "", "Ann", "1"), row(50, 100, "", "Bob", "2")), false, r -> false, ListMerge.UNKNOWN);
        a.add(screen(row(0, 10, "", "Friends"), row(10, 40, "", "Ann", "1"), row(40, 70, "", "Bob", "2"), row(70, 100, "", "Cleo", "3")), false, r -> false,
                ListMerge.UNKNOWN);
        Check.eq(l("Ann | 1", "Bob | 2", "Friends", "Cleo | 3"), texts(a.rows), "told of");
    }

    private static List<ListRow> bars(ListRow... rows) {
        List<ListRow> all = screen(seen(row(0, 10, "", "Top"), "top"));
        all.addAll(Arrays.asList(rows));
        all.add(seen(row(80, 85, "", "Chat"), "chat"));
        all.add(seen(row(90, 100, "", "Buy"), "buy"));
        return all;
    }

    /** Rows that all say the same: their views, or their numbers, tell which of them came again. */
    private static void rowsThatSayTheSame() {
        for (boolean recycles : new boolean[] {false, true}) {
            for (int step = 1; step <= 5; step++) {
                ListAnswer a = new ListAnswer(false, 99, r -> false);
                for (int from = 0; from <= 20; from += step) {
                    List<ListRow> now = new ArrayList<>();
                    for (int i = 0; i < 5; i++) {
                        now.add(numbered(seen(row(i * 20, i * 20 + 20, "", "OK"), recycles ? "view " + i : "row " + (from + i)), from + i));
                    }
                    a.add(now, recycles, r -> false, ListMerge.JOINED);
                    Check.eq(from + 5, a.rows.size(), "each row once, step " + step);
                }
                Check.eq(0, a.gaps.size(), "nothing missing");
            }
        }
    }

    /**
     * Two apps of one name and size below each other, in a list that numbers no rows (Compose): each is told once, and a
     * page that shows nothing new shows no progress. That holds where the views are others at each look, too, as long as
     * the two screens share another row.
     */
    private static void twinsInAListWithoutNumbers() {
        int total = 14, fit = 6;
        for (boolean lasting : new boolean[] {true, false}) {
            for (int alike = 2; alike <= (lasting ? 4 : 2); alike++) {
                for (int twin = 0; twin <= total - alike; twin++) {
                    for (int step = 1; step < (lasting ? fit : fit - 2); step++) {
                        String what = alike + " alike from row " + twin + ", step " + step + (lasting ? "" : ", other views");
                        ListAnswer a = new ListAnswer(false, 99, r -> false);
                        int looks = 0;
                        for (int from = 0, again = 0; again < 3; from = Math.min(from + step, total - fit)) {
                            List<ListRow> now = new ArrayList<>();
                            for (int i = from; i < from + fit; i++) {
                                boolean one = i >= twin && i < twin + alike;
                                now.add(seen(row((i - from) * 20, (i - from) * 20 + 20, "", one ? "Lab" : "App " + i, one ? "94 kB" : i + " MB"),
                                        "row " + i + (lasting ? "" : " look " + looks)));
                            }
                            looks++;
                            a.add(now, true, r -> false, ListMerge.JOINED);
                            if (from < total - fit) continue;
                            if (again++ > 0) Check.that(!a.progress, "nothing new at the end, " + what);
                        }
                        List<String> all = new ArrayList<>();
                        for (int i = 0; i < total; i++) all.add(i >= twin && i < twin + alike ? "Lab | 94 kB" : "App " + i + " | " + i + " MB");
                        Check.eq(all, texts(a.rows), "each once, " + what);
                    }
                }
            }
        }
    }

    /**
     * Lists that number no rows and keep the view of a row while it is on screen, many rows saying the same, at any height
     * and scrolled by any part of it: no row is told twice or lost where the two screens share none, or one of which any
     * part is in view. The views of rows that left are used again.
     */
    private static void listsWithoutNumbersAtRandom() {
        for (int seed = 0; seed < 3000; seed++) {
            java.util.Random random = new java.util.Random(seed);
            boolean up = random.nextInt(3) == 0;
            int total = 6 + random.nextInt(20), high = 10 + 2 * random.nextInt(12), step = random.nextBoolean() ? 100 : 50 + random.nextInt(50);
            // Two in a row at least say the same, and no two others do.
            String[] says = new String[total];
            for (int i = 0; i < total; i++) says[i] = i > 0 && random.nextInt(3) == 0 ? says[i - 1] : "App " + i;
            int end = Math.max(0, total * high - 100);
            ListAnswer a = new ListAnswer(up, 99, r -> false);
            java.util.Map<Integer, Object> views = new java.util.HashMap<>();
            java.util.ArrayDeque<Object> left = new java.util.ArrayDeque<>();
            for (int at = 0, again = 0; again < 3; at = Math.min(end, at + step)) {
                int top = up ? end - at : at;
                List<ListRow> now = new ArrayList<>();
                for (int k = 0; k < total; k++) {
                    int i = up ? total - 1 - k : k, y = i * high - top;
                    if (y + high <= 0 || y >= 100) {
                        if (views.containsKey(i)) left.addLast(views.remove(i));
                        continue;
                    }
                    // Its size stands in the lower half and is out of view while that is.
                    boolean whole = y + high / 2 < 100;
                    ListRow r = whole ? row(Math.max(0, y), Math.min(100, y + high), "", says[i], "94 kB") : row(y, 100, "", says[i]);
                    r.atStart = up ? y + high >= 100 : y <= 0;
                    r.atEnd = up ? y <= 0 : y + high >= 100;
                    r.view = i;
                    now.add(r);
                }
                for (ListRow r : now) {
                    Object v = views.get(r.view);
                    if (v == null) views.put((Integer) r.view, v = left.size() > 2 ? left.pollFirst() : "view " + seed + " " + at + " " + r.view);
                    r.view = v;
                }
                a.add(now, true, r -> false, ListMerge.JOINED);
                if (at == end && again++ > 0) Check.that(!a.progress, "nothing new at the end, seed " + seed);
            }
            List<String> all = new ArrayList<>();
            for (int k = 0; k < total; k++) all.add(says[up ? total - 1 - k : k] + " | 94 kB");
            Check.eq(all, texts(a.rows), "each once, seed " + seed);
        }
    }

    /** Contacts: a page ends behind the first of two of one name and the next begins with the second, in one column or two. */
    private static void numberedTwinsOnBothSidesOfAnEdge() {
        for (int columns = 1; columns <= 2; columns++) {
            for (int step : new int[] {4, 6}) {
                ListAnswer a = new ListAnswer(false, 99, r -> false);
                List<String> all = new ArrayList<>();
                for (int i = 0; i < 18; i++) all.add(i == 5 || i == 6 ? "Kim" : "Person " + i);
                for (int from = 0; from + 6 <= 18; from += step) {
                    List<ListRow> now = new ArrayList<>();
                    for (int i = from; i < from + 6; i++) {
                        ListRow r = row((i - from) / columns * 20, (i - from) / columns * 20 + 20, "", all.get(i));
                        r.place = r.number = Arrays.asList(i / columns, i % columns);
                        now.add(r);
                    }
                    a.add(now, true, r -> false, ListMerge.JOINED);
                }
                Check.eq(step == 4 ? all.subList(0, 18) : all, texts(a.rows), "each once, " + columns + " columns, step " + step);
            }
        }
    }

    private static ListAnswer answer(boolean up, List<List<ListRow>> screens) {
        ListAnswer a = new ListAnswer(up, 99, r -> false);
        for (List<ListRow> s : screens) a.add(s, true, r -> false, ListMerge.JOINED);
        return a;
    }

    /** A number right behind the last one is no sign of another row when the row kept its view or its place. */
    private static void numbersThatShiftOrStartAgain() {
        // One came in at the top.
        List<ListRow> was = screen(seen(numbered(row(0, 50, "", "Ann"), 4), "v1"), seen(numbered(row(50, 100, "", "Kim"), 5), "v2"));
        List<ListRow> now = screen(seen(numbered(row(0, 50, "", "Kim"), 6), "v2"), seen(numbered(row(50, 100, "", "Lee"), 7), "v1"));
        Check.eq(l("Ann", "Kim", "Lee"), texts(answer(false, Arrays.asList(was, now)).rows), "a new row at the top");
        // Up, from the last: a message came, and the list gave all of them other views.
        was = screen(seen(numbered(row(50, 100, "", "Ann"), 4), "v1"), seen(numbered(row(0, 50, "", "Kim"), 5), "v2"));
        now = screen(seen(numbered(row(50, 100, "", "Kim"), 6), "v3"), seen(numbered(row(0, 50, "", "Lee"), 7), "v2"));
        was.get(1).place = now.get(0).place = 40;
        Check.eq(l("Ann", "Kim", "Lee"), texts(answer(true, Arrays.asList(was, now)).rows), "a new message at the end");
        // Lists in a list, each with numbers of its own: the end of it is no news, however often it is looked at.
        List<List<ListRow>> looks = new ArrayList<>();
        for (int look = 0; look < 3; look++) {
            List<ListRow> s = new ArrayList<>();
            for (int i = 0; i < 5; i++) s.add(seen(numbered(row(i * 20, i * 20 + 20, "", "Row " + i), (i + 3) % 5), "v" + i));
            looks.add(s);
        }
        ListAnswer a = answer(false, looks);
        Check.eq(5, a.rows.size(), "each once");
        Check.that(!a.progress, "nothing new at the end");
        // The first of the two is not the last of its screen.
        was = screen(numbered(row(0, 40, "", "Ann"), 3), numbered(row(40, 80, "", "Kim"), 4), numbered(row(80, 100, "", "Lee"), 5));
        now = screen(numbered(row(0, 50, "", "Kim"), 6), numbered(row(50, 100, "", "Mia"), 7));
        Check.eq(l("Ann", "Kim", "Lee", "Kim", "Mia"), texts(answer(false, Arrays.asList(was, now)).rows), "one between them");
    }

    /** The edge of a list without numbers runs between the name of an app and its size: that is one row still. */
    private static void aRowCutBetweenItsLabels() {
        List<ListRow> one = screen(seen(row(0, 80, "", "Clock", "1 MB"), "v1"), seen(row(80, 100, "", "Files"), "v2"));
        List<ListRow> two = screen(seen(row(0, 20, "", "664 kB"), "v2"), seen(row(20, 100, "", "Gallery", "2 MB"), "v3"));
        ListAnswer a = new ListAnswer(false, 99, r -> false);
        a.add(one, true, r -> false, ListMerge.JOINED);
        a.add(two, true, r -> false, ListMerge.JOINED);
        Check.eq(l("Clock | 1 MB", "Files | 664 kB", "Gallery | 2 MB"), texts(a.rows), "a cut row is one row");
    }

    /** Three that say the same, high enough that two fill the screen: the one in the middle is on both screens, cut off. */
    private static void aViewOnBothScreensTells() {
        List<ListRow> one = screen(seen(row(0, 40, "", "Kim", "Missed"), "v1"), seen(row(40, 100, "", "10:00", "Kim", "Missed"), "v2"));
        List<ListRow> two = screen(seen(row(0, 40, "", "Kim", "Missed"), "v2"), seen(row(40, 100, "", "10:00", "Kim", "Missed"), "v3"));
        Check.eq(l("Kim | Missed", "10:00 | Kim | Missed", "10:00 | Kim | Missed"), texts(answer(false, Arrays.asList(one, two)).rows), "the last one is new");
    }

    /** A keyboard comes and goes beside a list that is read: it shows less of the same rows, and more of those before. */
    private static void theListChangesItsHeight() {
        // First and last row on screen.
        int[][] looks = {{1, 4}, {1, 2}, {2, 3}, {3, 4}, {4, 5}, {5, 6}, {1, 6}, {5, 10}, {5, 6}, {9, 10}, {10, 11}, {6, 12}, {11, 15}};
        for (boolean recycles : new boolean[] {false, true}) {
            for (boolean same : new boolean[] {false, true}) {
                ListAnswer a = new ListAnswer(false, 99, r -> false);
                for (int[] look : looks) {
                    List<ListRow> now = new ArrayList<>();
                    for (int i = look[0]; i <= look[1]; i++) {
                        int top = 10 + (i - look[0]) * 20;
                        // The last one is cut off and shows its first label only.
                        boolean cut = i == look[1] && !same;
                        ListRow r = seen(cut ? row(top, top + 20, "", "Row " + i) : row(top, top + 20, "", same ? "OK" : "Row " + i, i + " EUR"),
                                recycles ? "view " + i % 7 : "row " + i);
                        if (same) r = seen(row(top, top + 20, "", "OK"), recycles ? "view " + i % 7 : "row " + i);
                        r.atEnd = cut;
                        now.add(numbered(r, i));
                    }
                    a.add(now, recycles, r -> false, ListMerge.JOINED);
                    Check.eq(Math.max(look[1], a.rows.size()), a.rows.size(), "every row, " + Arrays.toString(look));
                }
                Check.eq(15, a.rows.size(), "each row once, " + texts(a.rows));
                for (int i = 0; i < 14 && !same; i++) Check.eq("Row " + (i + 1) + " | " + (i + 1) + " EUR", texts(a.rows).get(i), "in order and whole");
            }
        }
    }

    /** Read while the page of a list was being laid out for a keyboard that went: rows of the higher list, cut where the lower one ended. */
    private static void readWhileTheKeyboardGoes() {
        ListAnswer a = new ListAnswer(false, 99, r -> false);
        a.add(screen(seen(row(0, 10, "", "Top"), "top"), seen(row(10, 20, "", "Kind", "All"), "kind"), seen(row(20, 38, "", "Row 9", "9 EUR"), "row 9"),
                seen(row(40, 58, "", "Row 10", "10 EUR"), "row 10")), false, r -> false, ListMerge.JOINED);
        List<ListRow> now = new ArrayList<>();
        for (int i = 10; i <= 16; i++) now.add(seen(row((i - 10) * 20, (i - 10) * 20 + 18, "", "Row " + i, i + " EUR"), "row " + i));
        now.add(seen(row(40, 50, "", "Chat"), "chat"));
        now.add(seen(row(60, 70, "", "Buy"), "buy"));
        a.add(now, false, r -> false, ListMerge.JOINED);
        now = screen(seen(row(0, 10, "", "Top"), "top"), seen(row(10, 20, "", "Kind"), "kind"));
        for (int i = 10; i <= 12; i++) now.add(seen(row((i - 10) * 20, (i - 10) * 20 + 18, "", "Row " + i, i + " EUR"), "row " + i));
        now.add(seen(row(60, 65, "", "Row 13"), "row 13"));
        now.add(seen(row(80, 90, "", "Chat"), "chat"));
        a.add(now, false, r -> false, ListMerge.JOINED);
        now = screen(seen(row(0, 10, "", "Top"), "top"), seen(row(10, 20, "", "Kind", "All"), "kind"));
        for (int i = 12; i <= 18; i++) now.add(seen(row((i - 12) * 15, (i - 12) * 15 + 14, "", "Row " + i, i + " EUR"), "row " + i));
        now.add(seen(row(80, 90, "", "Chat"), "chat"));
        now.add(seen(row(90, 100, "", "Buy"), "buy"));
        a.add(now, false, r -> false, ListMerge.JOINED);
        List<String> rows = new ArrayList<>(texts(a.rows));
        rows.removeIf(t -> !t.startsWith("Row"));
        List<String> all = new ArrayList<>();
        for (int i = 9; i <= 18; i++) all.add("Row " + i + " | " + i + " EUR");
        Check.eq(all, rows, "each row once");
    }

    /** The keyboard goes at the end of the list: above the rows of the lower one stands the end of a row that was told. */
    private static void aCutRowComesBackAboveTheEnd() {
        String[] names = {"Car", "Rent", "Gym", "Books", "Garden", "Biscuit (dog)", "Meter", "Flat", "Music", "Bike"};
        for (boolean recycles : new boolean[] {false, true}) {
            for (boolean sameDate : new boolean[] {false, true}) {
                ListAnswer a = new ListAnswer(false, 99, r -> false);
                for (int[] look : new int[][] {{1, 6}, {5, 9}, {7, 10}, {6, 10}}) {
                    List<ListRow> now = new ArrayList<>();
                    for (int i = look[0]; i <= look[1]; i++) {
                        int top = (i - look[0]) * 20;
                        String date = sameDate ? "6 Dec" : i + " Dec";
                        boolean cut = look[1] - look[0] == 4 && look[1] == 10 && i == 6;
                        now.add(numbered(seen(cut ? row(top, top + 20, "", date) : row(top, top + 20, "", names[i - 1], date),
                                recycles ? "view " + i % 7 : "row " + i), i));
                    }
                    a.add(now, recycles, r -> false, ListMerge.JOINED);
                }
                List<String> all = new ArrayList<>();
                for (int i = 1; i <= 10; i++) all.add(names[i - 1] + " | " + (sameDate ? 6 : i) + " Dec");
                Check.eq(all, texts(a.rows), "each note once, recycles " + recycles);
            }
        }
    }

    /** A page that uses its nodes again for other rows, of which many say the same: none is taken for one that was told. */
    private static void aPageUsesItsNodesAgain() {
        // How far a scroll goes of the six rows on screen, and how many nodes there are.
        for (int[] list : new int[][] {{5, 8}, {4, 7}, {3, 6}, {6, 6}, {6, 9}, {4, 6}}) {
            for (int seed = 0; seed < 200; seed++) {
                java.util.Random random = new java.util.Random(seed);
                int total = 60, fit = 6;
                String[] says = new String[total];
                for (int i = 0; i < total; i++) says[i] = random.nextInt(10) < 6 ? "Open" : random.nextInt(2) == 0 ? "Done" : "Order " + i;
                ListAnswer a = new ListAnswer(false, 999, r -> false);
                for (int from = 0; ; from = Math.min(from + list[0], total - fit)) {
                    List<ListRow> now = new ArrayList<>();
                    for (int i = from; i < from + fit; i++) now.add(seen(row((i - from) * 20, (i - from) * 20 + 18, "", says[i]), "node " + i % list[1]));
                    a.add(now, false, r -> false, ListMerge.UNKNOWN);
                    if (from == total - fit) break;
                }
                // Where no two screens share a row, one that says the same in the same node cannot be told from it, but it is said.
                Check.that(a.rows.size() == total || list[0] >= fit && (a.rows.size() > total || !a.gaps.isEmpty()),
                        Arrays.toString(list) + " " + seed + ": " + a.rows.size() + " rows, gaps " + a.gaps.size());
            }
        }
        // Rows that are all alike, and a page known to have gone further than it shows.
        ListAnswer a = new ListAnswer(false, 99, r -> false);
        for (int look = 0; look < 3; look++) {
            List<ListRow> now = new ArrayList<>();
            for (int i = 0; i < 4; i++) now.add(seen(row(i * 20 + look * 7, i * 20 + look * 7 + 18, "", "OK"), "node " + i));
            a.add(now, false, r -> false, ListMerge.PASSED);
        }
        Check.eq(12, a.rows.size(), "each is another one");
        Check.eq(2, a.gaps.size(), "and others are missing");
    }

    /** A bar at the end of a list that changes its height: at another place each time, and missing for one look. */
    private static void aBarIsToldOnceWhereItIsSeenLast() {
        for (int away = -1; away < 4; away++) {
            ListAnswer a = new ListAnswer(false, 99, r -> false);
            int[][] looks = {{1, 5}, {3, 4}, {4, 8}, {7, 8}, {8, 12}};
            for (int look = 0; look < looks.length; look++) {
                List<ListRow> now = new ArrayList<>();
                int from = looks[look][0], to = looks[look][1];
                for (int i = from; i <= to; i++) now.add(seen(row((i - from) * 20, (i - from) * 20 + 20, "", "Row " + i, i + " EUR"), "row " + i));
                if (look != away) {
                    now.add(now.size() - 1, seen(row((to - from) * 20 - 5, (to - from) * 20 + 15, "", "Chat"), "button")); // over the last row
                    now.add(seen(row((to - from) * 20 + 20, (to - from) * 20 + 30, "", "3 chosen", "Next"), "bar"));
                }
                a.add(now, false, r -> false, ListMerge.JOINED);
            }
            List<String> all = new ArrayList<>();
            for (int i = 1; i <= 12; i++) all.add("Row " + i + " | " + i + " EUR");
            all.add(11, "Chat");
            all.add("3 chosen | Next");
            Check.eq(all, texts(a.rows), "the bar once, away at look " + away);
        }
    }

    /** The same with a note that comes up in the smaller list: it is new, and the rows around it are not. */
    private static void aNoteComesUpInASmallerList() {
        ListAnswer a = new ListAnswer(false, 99, r -> false);
        for (int[] look : new int[][] {{1, 8}, {2, 3}, {4, 5}, {8, 9}}) {
            List<ListRow> now = new ArrayList<>();
            for (int i = look[0]; i <= look[1]; i++) now.add(seen(row((i - look[0]) * 20, (i - look[0]) * 20 + 20, "", "Row " + i, i + " EUR"), "row " + i));
            if (look[0] > 1 && look[0] < 8) now.add(seen(row(40, 50, "", "Saved"), "note"));
            a.add(now, false, r -> false, ListMerge.JOINED);
        }
        Check.eq(l("Row 1 | 1 EUR", "Row 2 | 2 EUR", "Row 3 | 3 EUR", "Row 4 | 4 EUR", "Row 5 | 5 EUR", "Row 6 | 6 EUR", "Row 7 | 7 EUR", "Row 8 | 8 EUR",
                "Saved", "Row 9 | 9 EUR"), texts(a.rows), "each once");
    }

    /** Two screens without a row in common: what was passed is said, unless it is known that nothing was. */
    private static void rowsAreMissing() {
        String[] joints = {"joined", "nobody knows", "passed"};
        for (int joint = ListMerge.JOINED; joint <= ListMerge.PASSED; joint++) {
            ListAnswer a = new ListAnswer(false, 99, r -> false);
            a.add(bars(row(20, 50, "", "Ann", "1"), row(50, 80, "", "Bob", "2")), false, r -> false, ListMerge.JOINED);
            a.add(bars(row(20, 50, "", "Finn", "6"), row(50, 80, "", "Gwen", "7")), false, r -> false, joint);
            Check.eq(l("Top", "Ann | 1", "Bob | 2", "Finn | 6", "Gwen | 7", "Chat", "Buy"), texts(a.rows), "the bars once, " + joints[joint]);
            Check.eq(joint == ListMerge.JOINED ? 0 : 1, a.gaps.size(), joints[joint]);
            if (joint != ListMerge.JOINED) Check.eq(l("Bob", "Finn"), Arrays.asList(a.gaps.get(0)), "between these two");
        }
        // Rows like those before mean nothing when the list is known to have gone too far.
        ListAnswer a = new ListAnswer(false, 99, r -> false);
        List<ListRow> one = screen(row(0, 50, "", "OK"), row(50, 100, "", "OK")), two = screen(row(0, 50, "", "OK"), row(50, 100, "", "OK"));
        a.add(one, false, r -> false, ListMerge.JOINED);
        Check.that(!a.surelyMeets(two, false), "it could be another row");
        a.add(two, false, r -> false, ListMerge.PASSED);
        Check.eq(4, a.rows.size(), "all of them are new");
        Check.eq(1, a.gaps.size(), "and some are missing");
    }

    /** The first screen is lined up again once its last row is known to be a wrapper. */
    private static void wrapperOpenedLater() {
        for (int max : new int[] {2, 9}) {
            List<List<ListRow>> screens = Arrays.asList(
                    screen(row(0, 20, "", "Customers"), holder(row(20, 100, "", "1", "Ann", "2", "Bob"),
                            row(20, 60, "", "1", "Ann"), row(60, 100, "", "2", "Bob"))),
                    screen(row(0, 40, "", "2", "Bob"), row(40, 80, "", "3", "Cem")));
            Check.eq(max == 2 ? l("Customers", "1 | Ann") : l("Customers", "1 | Ann", "2 | Bob", "3 | Cem"),
                    answer(false, max, 1, screens), "its rows stand in for it, max " + max);
        }
    }

    /** Posts higher than half the list: both that two screens share are cut off, and all end with the same buttons. */
    private static void highPostsWithTheSameButtons() {
        for (boolean recycles : new boolean[] {false, true}) {
            List<List<ListRow>> screens = new ArrayList<>();
            for (int i = 1; i < 6; i++) {
                ListRow rest = row(0, 5, "", "Like", "Share"), post = row(8, 65, "", "Author " + i, "Post " + i, "Like", "Share"),
                        next = row(68, 100, "", "Author " + (i + 1), "Post " + (i + 1));
                rest.view = "view " + (i - 1);
                post.view = "view " + i;
                next.view = "view " + (i + 1);
                screens.add(i == 1 ? screen(post, next) : screen(rest, post, next));
            }
            List<String> all = new ArrayList<>();
            for (int i = 1; i < 6; i++) all.add("Author " + i + " | Post " + i + " | Like | Share");
            all.add("Author 6 | Post 6");
            Check.eq(all, texts(read(false, recycles, screens)), "each post once");
        }
    }

    /** The date above a chat sticks to the top while it is read upwards. */
    private static void stickyHeaderReadUpwards() {
        ListRow day = row(0, 10, "", "Wednesday");
        List<List<ListRow>> screens = Arrays.asList(
                screen(row(70, 100, "", "Mina", "Six"), row(40, 70, "", "Lea", "Five"), row(10, 40, "", "Mina", "Four"), new ListRow(day)),
                screen(row(70, 100, "", "Mina", "Four"), row(40, 70, "", "Lea", "Three"), row(10, 40, "", "Mina", "Two"), new ListRow(day)),
                screen(row(75, 100, "", "Mina", "Two"), row(45, 75, "", "Lea", "One"), row(35, 45, "", "Wednesday"),
                        row(10, 35, "", "Lea", "Zero"), row(0, 10, "", "Tuesday")));
        Check.eq(l("Tuesday", "Lea | Zero", "Wednesday", "Lea | One", "Mina | Two", "Lea | Three", "Mina | Four", "Lea | Five", "Mina | Six"),
                answer(true, 20, 9, screens), "each date once, above its messages");
        ListAnswer few = new ListAnswer(true, 7, r -> false);
        for (List<ListRow> s : screens.subList(0, 2)) few.add(s, false, r -> false, ListMerge.UNKNOWN);
        Check.that(!few.full && few.rows.size() == 6, "a date that floated along is no further item");

        // Older messages came in above, those on screen stayed where they are.
        Check.eq(l("Wednesday", "Mina | Four", "Loading", "Lea | Five", "Mina | Six"), answer(true, 9, 9, Arrays.asList(
                screen(row(70, 100, "", "Mina", "Six"), row(40, 70, "", "Lea", "Five"), row(20, 40, "", "Wednesday"), row(0, 20, "", "Loading")),
                screen(row(70, 100, "", "Mina", "Six"), row(40, 70, "", "Lea", "Five"), row(10, 40, "", "Mina", "Four"), new ListRow(day)))),
                "the date goes up with them");
        // Both rows the screens share are cut off, one under the date and one at the other edge.
        Check.eq(l("Wednesday", "Mina | Four", "Lea | Five | 9:05", "Mina | Six | 9:06"), answer(true, 9, 9, Arrays.asList(
                screen(row(20, 100, "", "Mina", "Six", "9:06"), row(0, 20, "", "9:05"), new ListRow(day)),
                screen(row(70, 100, "", "Mina"), row(40, 70, "", "Lea", "Five", "9:05"), row(10, 40, "", "Mina", "Four"), new ListRow(day)))),
                "lined up without the date");

        // Not one that floats: a short row that comes again.
        Check.eq(l("OK", "Lea | Two", "OK", "Lea | One"), answer(true, 9, 9, Arrays.asList(
                screen(row(50, 100, "", "Lea", "One"), row(10, 50, "", "OK")),
                screen(row(60, 100, "", "OK"), row(20, 60, "", "Lea", "Two"), row(0, 20, "", "OK")))), "another row that says the same");
    }

    /** What sticks to the top while a list is read downwards, over a list that shows two rows at a time. */
    private static void stickyHeaderReadDownwards() {
        Check.eq(l("Today", "Ann | One", "Bob | Two", "Ann | Three"), answer(false, 9, 9, Arrays.asList(
                screen(row(0, 10, "", "Today"), row(10, 50, "", "Ann", "One"), row(50, 90, "", "Bob", "Two")),
                screen(row(0, 10, "", "Today"), row(10, 50, "", "Bob", "Two"), row(50, 90, "", "Ann", "Three")))), "one shared row is enough");
        Check.eq(l("Today", "Ann | One", "Bob | Two", "Ann | Three"), answer(false, 9, 9, Arrays.asList(
                screen(row(0, 10, "", "Today"), row(10, 80, "", "Ann", "One"), row(80, 100, "", "Bob")),
                screen(row(0, 10, "", "Today"), row(0, 20, "", "One"), row(20, 80, "", "Bob", "Two"), row(80, 100, "", "Ann", "Three")))),
                "or two that are cut off");
        // A bar at either end, moved by a rounded pixel, and a part of the page that came in between.
        Check.eq(l("Menu | Find us", "Pasta | 14", "Guests", "Anna | Good", "Imprint", "Book", "Chat"), answer(false, 9, 9, Arrays.asList(
                screen(row(0, 10, "", "Menu", "Find us"), row(10, 60, "", "Pasta", "14"), row(60, 70, "", "Guests"),
                        row(70, 80, "", "Imprint"), row(80, 90, "", "Book"), row(90, 95, "", "Chat")),
                screen(row(0, 10, "", "Menu", "Find us"), row(0, 30, "", "Pasta", "14"), row(30, 40, "", "Guests"),
                        row(40, 70, "", "Anna", "Good"), row(70, 80, "", "Imprint"), row(82, 92, "", "Book"), row(91, 96, "", "Chat")))),
                "the bars do not count");
    }

    /** A block of messages read as one row: a name comes again with every message. */
    private static void repeatedLabelsInOneRow() {
        ListRow first = row(0, 100, "", "Mina", "Hi", "Lea", "Yes");
        Check.that(first.take(row(0, 100, "", "Lea", "Yes", "Mina", "Bye"), false), "there is more");
        Check.eq("Mina | Hi | Lea | Yes | Mina | Bye", first.text(), "the name comes again");
        Check.that(!first.take(row(0, 100, "", "Mina", "Bye"), false), "nothing new in a part");
        Check.that(first.take(row(0, 100, "", "Bye", "Mina", "Bye"), false), "said twice is more than said once");
    }
}
