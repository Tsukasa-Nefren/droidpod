package me.hyunseob.droidpod;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;

/**
 * A small, dependency-free OCR for clean on-screen Latin text: digits, letters with their accents and common
 * punctuation. It finds the plain areas of a picture (page, card, button), takes what stands on each of them
 * apart into shapes, puts the shapes in lines and lets a small neural net name every glyph from its picture and
 * its place on the line. The net's weights are in OcrTemplates, made by scripts/gen_ocr_templates.py.
 *
 * It runs entirely on the phone: no Play Services, no network, no model file.
 * It does not read Hangul, CJK, cursive or text over photos; the result carries a per-line confidence so a
 * caller can tell when to fall back to phone_get_tree or a screenshot.
 *
 * Pure Java (no android.* imports) so the plain-JVM tests cover it directly.
 */
final class OcrEngine {
    static final String ENGINE = "lightweight_latin_v2";
    /** Largest region (in pixels) the engine accepts for one call: the whole inner display. */
    static final int MAX_PIXELS = FoldDisplay.INNER_WIDTH * FoldDisplay.INNER_HEIGHT;
    /** The inner display full of small text has about 4000 letters in 60 to 100 lines, and more pieces than letters. */
    static final int MAX_LINES = 300;
    private static final int MAX_SHAPES = 8000;
    /** A full page asks the net about 5000 times; a photo has shapes without end that are never letters. */
    private static final int MAX_ASKED = 12000;

    static final class Line {
        final String text;
        final int left, top, right, bottom;
        final float confidence;

        Line(String text, int left, int top, int right, int bottom, float confidence) {
            this.text = text;
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
            this.confidence = confidence;
        }

        /** Whether another line stands at the same height, so that both are read as one. */
        private boolean beside(Line o) {
            int low = Math.min(bottom - top, o.bottom - o.top);
            return (Math.min(bottom, o.bottom) - Math.max(top, o.top)) * 2 > low && Math.abs(bottom - o.bottom) * 2 < low;
        }
    }

    static final class Result {
        final List<Line> lines;
        final float confidence;
        /** The lines as text: what stands side by side is one line here. */
        final String text;
        /** Part of the region was left out because it holds more than the engine reads at once. */
        final boolean truncated;

        Result(List<Line> found, boolean truncated) {
            lines = new ArrayList<>();
            this.truncated = truncated;
            List<Line> left = new ArrayList<>(found);
            Collections.sort(left, (a, b) -> a.top != b.top ? Integer.compare(a.top, b.top) : Integer.compare(a.left, b.left));
            StringBuilder all = new StringBuilder();
            float sum = 0;
            int chars = 0;
            while (!left.isEmpty()) {
                Line first = left.get(0);
                List<Line> row = new ArrayList<>();
                for (Line l : left) if (l == first || first.beside(l)) row.add(l);
                left.removeAll(row);
                Collections.sort(row, (a, b) -> Integer.compare(a.left, b.left));
                for (Line l : row) {
                    if (all.length() > 0) all.append(l == row.get(0) ? '\n' : ' ');
                    all.append(l.text);
                    sum += l.confidence * l.text.length();
                    chars += l.text.length();
                }
                lines.addAll(row);
            }
            text = all.toString();
            confidence = chars == 0 ? 0f : sum / chars;
        }
    }

    static Result recognize(int[] argb, int width, int height) {
        if (argb == null || width <= 0 || height <= 0 || argb.length < width * height
                || (long) width * height > MAX_PIXELS) {
            return new Result(Collections.<Line>emptyList(), false);
        }
        return new OcrEngine(argb, width, height).read();
    }

    /** Neighbouring pixels that differ by no more belong to one plain area; so a colour gradient is one, too. */
    private static final int STEP = 3;
    /** A plain area is a background when a square of this size fits into it. Strokes of letters are thinner. */
    private static final int ROOM = 9;
    /** What differs less from its background is no text. */
    private static final int FAINT = 18;
    private static final float INK = 0.45f, SMALL_INK = 0.33f;

    private final int width, height;
    private final byte[] lum;

    private OcrEngine(int[] argb, int width, int height) {
        this.width = width;
        this.height = height;
        lum = new byte[width * height];
        int last = 0;
        byte v = 0;
        for (int i = 0; i < lum.length; i++) {
            int c = argb[i];
            if (c != last) v = (byte) (((c >> 16 & 0xFF) * 77 + (c >> 8 & 0xFF) * 150 + (c & 0xFF) * 29 + 128) >> 8);
            lum[i] = v;
            last = c;
        }
    }

    // ------------------------------------------------------------ stretches of pixels, row by row, joined to shapes

    /** Horizontal stretches of pixels; those that touch are joined, and all of one shape have one root. */
    private static final class Runs {
        int[] from = new int[4096], to = new int[4096], up = new int[4096];
        final int[] row;
        int n;

        Runs(int height) {
            row = new int[height + 1];
        }

        int add(int a, int b) {
            if (n == from.length) {
                from = Arrays.copyOf(from, n * 2);
                to = Arrays.copyOf(to, n * 2);
                up = Arrays.copyOf(up, n * 2);
            }
            from[n] = a;
            to[n] = b;
            up[n] = n;
            return n++;
        }

        int root(int i) {
            while (up[i] != i) i = up[i] = up[up[i]];
            return i;
        }

        void join(int a, int b) {
            a = root(a);
            b = root(b);
            if (a < b) up[b] = a;
            else up[a] = b;
        }

        /** Joins the runs of row y with those they touch in the row above, corners included. */
        void joinAbove(int y) {
            if (y == 0) return;
            int a = row[y - 1], end = row[y];
            for (int i = end; i < n; i++) {
                while (a < end && to[a] < from[i]) a++;
                for (int k = a; k < end && from[k] <= to[i]; k++) join(i, k);
            }
        }

        /** The first run of row y that ends behind x. */
        int at(int y, int x) {
            int lo = row[y], hi = row[y + 1];
            while (lo < hi) {
                int m = (lo + hi) >>> 1;
                if (to[m] > x) hi = m;
                else lo = m + 1;
            }
            return lo;
        }
    }

    /** One connected shape: what stands on a background, or the ink of a glyph. */
    private static final class Shape {
        int l = Integer.MAX_VALUE, t = Integer.MAX_VALUE, r = -1, b = -1, count;
        /** Brightness of the background, whether the ink is brighter, and how far the ink is away from it. */
        float ground;
        /** How much the background varies around it: much where it is only the soft edge between two of them. */
        float uneven;
        boolean bright;
        int peak, second, id;

        Shape() {
        }

        Shape(int id, Shape on) {
            this.id = id;
            ground = on.ground;
            bright = on.bright;
        }

        int w() {
            return r - l + 1;
        }

        int h() {
            return b - t + 1;
        }

        /** Whether both are drawn in about the same colour: the lines of a plan are no accents of the words on it. */
        boolean like(Shape o) {
            return bright == o.bright && peak * 5 > o.peak * 2 && o.peak * 5 > peak * 2;
        }

        void add(int y, int from, int to) {
            if (from < l) l = from;
            if (to > r) r = to - 1;
            if (y < t) t = y;
            if (y > b) b = y;
            count += to - from;
        }

        void add(Shape o) {
            l = Math.min(l, o.l);
            t = Math.min(t, o.t);
            r = Math.max(r, o.r);
            b = Math.max(b, o.b);
            count += o.count;
            peak = Math.max(peak, o.peak);
            second = Math.max(second, o.second);
        }
    }

    private Runs plain;
    /** For every run of plain: whether it is part of a background. */
    private boolean[] isGround;

    /** Finds the plain areas and which of them are backgrounds. */
    private void findPlain(int room) {
        plain = null; // of a grainy picture it is so large that two do not fit into the memory of an app
        isGround = null;
        Runs p = new Runs(height);
        boolean[] roomy = new boolean[p.from.length];
        int[] deep = new int[width];
        for (int y = 0; y < height; y++) {
            p.row[y] = p.n;
            int row = y * width, a = y == 0 ? 0 : p.row[y - 1], end = p.n;
            for (int x = 0; x < width; ) {
                int from = x, last = lum[row + x] & 0xFF;
                while (++x < width) {
                    int v = lum[row + x] & 0xFF, d = v - last;
                    if (d > STEP || d < -STEP) break;
                    last = v;
                }
                int id = p.add(from, x);
                if (id >= roomy.length) roomy = Arrays.copyOf(roomy, id * 2);
                boolean known = false;
                while (a < end && p.to[a] <= from) a++;
                for (int k = a; k < end && p.from[k] < x; k++) {
                    int i = row + Math.max(from, p.from[k]), to = row + Math.min(x, p.to[k]);
                    while (i < to && !near(i, i - width)) i++;
                    if (i == to) continue;
                    p.join(id, k);
                    known |= roomy[k];
                }
                // what continues a background is one: only elsewhere it must be seen whether the square fits
                if (known) {
                    roomy[id] = true;
                    continue;
                }
                for (int k = from, free = 0; k < x; k++) {
                    deep[k] = y > 0 && near(row + k, row + k - width) ? deep[k] + 1 : 1;
                    if (deep[k] < room) free = 0;
                    else if (++free == room) roomy[id] = true;
                }
            }
        }
        p.row[height] = p.n;
        for (int i = 0; i < p.n; i++) if (roomy[i]) roomy[p.root(i)] = true;
        for (int i = 0; i < p.n; i++) roomy[i] = roomy[p.root(i)];
        plain = p;
        isGround = roomy;
    }

    private boolean near(int i, int k) {
        int d = (lum[i] & 0xFF) - (lum[k] & 0xFF);
        return d <= STEP && d >= -STEP;
    }

    private long groundArea() {
        long area = 0;
        for (int i = 0; i < plain.n; i++) if (isGround[i]) area += plain.to[i] - plain.from[i];
        return area;
    }

    private Runs stands;
    private Shape[] standing;

    /** What stands on the backgrounds: letters, often a whole word in one piece, icons, borders. */
    private void findStanding() {
        Runs s = new Runs(height);
        for (int y = 0; y < height; y++) {
            s.row[y] = s.n;
            int from = -1;
            for (int i = plain.row[y]; i < plain.row[y + 1]; i++) {
                if (!isGround[i]) {
                    if (from < 0) from = plain.from[i];
                } else if (from >= 0) {
                    s.add(from, plain.from[i]);
                    from = -1;
                }
            }
            if (from >= 0) s.add(from, width);
            s.joinAbove(y);
        }
        s.row[height] = s.n;
        Shape[] all = new Shape[s.n];
        int[] sum = new int[s.n], beside = new int[s.n];
        long[] squares = new long[s.n];
        for (int y = 0; y < height; y++) {
            for (int i = s.row[y]; i < s.row[y + 1]; i++) {
                int root = s.root(i), at = y * width;
                Shape c = all[root];
                if (c == null) all[root] = c = new Shape();
                c.add(y, s.from[i], s.to[i]);
                if (s.from[i] > 0) {
                    int v = lum[at + s.from[i] - 1] & 0xFF;
                    sum[root] += v;
                    squares[root] += v * v;
                    beside[root]++;
                }
                if (s.to[i] < width) {
                    int v = lum[at + s.to[i]] & 0xFF;
                    sum[root] += v;
                    squares[root] += v * v;
                    beside[root]++;
                }
            }
        }
        for (int i = 0; i < s.n; i++) {
            if (all[i] == null) continue;
            all[i].ground = beside[i] == 0 ? -1 : (float) sum[i] / beside[i];
            if (beside[i] > 0) all[i].uneven = (float) Math.sqrt(Math.max(0, (float) squares[i] / beside[i] - all[i].ground * all[i].ground));
        }
        stands = s;
        standing = all;
    }

    /**
     * The strokes of large letters are wide enough to pass for a background. A small plain area is one only when
     * something stands on it, and not just what is inside an O, an A or a B. True when it changed something.
     */
    private boolean dropLargeLetters() {
        Shape[] area = new Shape[plain.n];
        for (int y = 0; y < height; y++) {
            for (int i = plain.row[y]; i < plain.row[y + 1]; i++) {
                if (!isGround[i]) continue;
                int root = plain.root(i);
                if (area[root] == null) area[root] = new Shape();
                area[root].add(y, plain.from[i], plain.to[i]);
            }
        }
        boolean changed = false;
        boolean[] drop = new boolean[plain.n];
        for (int i = 0; i < plain.n; i++) {
            Shape a = area[i];
            if (a == null || a.h() > LARGE || a.w() > LARGE || a.l == 0 || a.t == 0 || a.r == width - 1 || a.b == height - 1) continue;
            if (!isPlate(i, a)) changed = drop[i] = true;
        }
        if (changed) for (int i = 0; i < plain.n; i++) isGround[i] &= !drop[plain.root(i)];
        return changed;
    }

    /** Whether a small plain area is a disc or a box that holds something, not a letter. */
    private boolean isPlate(int root, Shape a) {
        int w = a.w() + 2, h = a.h() + 2;
        byte[] on = new byte[w * h];
        for (int y = 1; y < h - 1; y++) {
            int row = a.t + y - 1;
            for (int i = plain.at(row, a.l); i < plain.row[row + 1] && plain.from[i] <= a.r; i++) {
                if (plain.root(i) == root) Arrays.fill(on, y * w + plain.from[i] - a.l + 1, y * w + plain.to[i] - a.l + 1, (byte) 1);
            }
        }
        int[] stack = new int[w * h];
        fill(on, w, h, 0, stack, (byte) 2);
        Shape one = null, two = null;
        boolean letter = true;
        for (int i = 0; i < on.length; i++) {
            if (on[i] != 0) continue;
            Shape hole = fill(on, w, h, i, stack, (byte) 3);
            if (hole.w() < 3 || hole.h() < 3) continue;
            if (two != null) return true;
            letter &= isInsideOfLetter(on, w, hole, a);
            if (one == null) one = hole;
            else two = hole;
        }
        // the two of a B are about as high, those of an i or ! are not
        letter &= two == null || Math.min(one.h(), two.h()) * 2 > Math.max(one.h(), two.h());
        if (one == null || letter || two == null && one.h() > 0.6f * h) return false;
        if (two != null && w < 1.1f * h && -gap(one.l, one.r, two.l, two.r) * 2 > Math.min(one.w(), two.w()) && Math.min(one.h(), two.h()) * 5 > h) return false;
        // a letter is open somewhere, or leaves a corner free
        int full = 0, open = 0;
        int[] above = new int[w];
        for (int y = 1; y < h - 1; y++) {
            int left = 0;
            for (int x = 1; x < w - 1; x++) {
                if (on[y * w + x] == 2) continue;
                full++;
                if (left > 0) open += x - left - 1;
                if (above[x] > 0) open += y - above[x] - 1;
                left = x;
                above[x] = y;
            }
        }
        return full + 1.57f * (w + h - 4) > 0.74f * w * h && open * 40 < w * h;
    }

    /** Whether a hole is as round and as empty as the inside of an o; a character on a disc has gaps, or the colour of the disc in it. */
    private boolean isInsideOfLetter(byte[] on, int w, Shape hole, Shape a) {
        if (hole.w() * 10 < hole.h() * 3 || hole.w() * 2 > hole.h() * 5 || hole.count * 10 < hole.w() * hole.h() * 7) return false;
        int at = (a.t - 1) * width + a.l - 1, disc = -1, bare = 0;
        for (int y = hole.t; y <= hole.b; y++) {
            int from = 0, to = 0;
            for (int x = hole.l; x <= hole.r; x++) {
                if (on[y * w + x] != 3) continue;
                if (to > 0 && x > to + 1) return false;
                if (to == 0) from = x;
                to = x;
            }
            if (disc < 0) disc = lum[at + y * width + from - 1] & 0xFF;
            for (int x = from + 2; x < to - 1 && y > hole.t + 1 && y < hole.b - 1; x++) {
                if (Math.abs((lum[at + y * width + x] & 0xFF) - disc) < FAINT && ++bare > 2) return false;
            }
        }
        return true;
    }

    /** Gives the connected free places around start a value and returns them. */
    private static Shape fill(byte[] on, int w, int h, int start, int[] stack, byte value) {
        Shape s = new Shape();
        int n = 1;
        stack[0] = start;
        on[start] = value;
        while (n > 0) {
            int i = stack[--n], x = i % w;
            s.add(i / w, x, x + 1);
            if (x > 0 && on[i - 1] == 0) on[stack[n++] = i - 1] = value;
            if (x < w - 1 && on[i + 1] == 0) on[stack[n++] = i + 1] = value;
            if (i >= w && on[i - w] == 0) on[stack[n++] = i - w] = value;
            if (i < w * (h - 1) && on[i + w] == 0) on[stack[n++] = i + w] = value;
        }
        return s;
    }

    /** No letter is read that is higher. */
    private static final int LARGE = 300;

    private Runs ink;
    private List<Shape> shapes;
    private boolean truncated;

    /** Takes the ink out of what stands on the backgrounds: what is nearly as dark (or bright) as it gets there. */
    private void findInk() {
        int[] high = new int[stands.n], low = new int[stands.n];
        Arrays.fill(low, 255);
        for (int y = 0; y < height; y++) {
            for (int i = stands.row[y]; i < stands.row[y + 1]; i++) {
                int root = stands.root(i), h = high[root], l = low[root];
                for (int p = y * width + stands.from[i], end = y * width + stands.to[i]; p < end; p++) {
                    int v = lum[p] & 0xFF;
                    if (v > h) h = v;
                    if (v < l) l = v;
                }
                high[root] = h;
                low[root] = l;
            }
        }
        for (int i = 0; i < stands.n; i++) {
            Shape c = standing[i];
            if (c == null) continue;
            if (c.ground < 0) c.ground = (high[i] + low[i]) / 2f;
            c.bright = high[i] - c.ground > c.ground - low[i];
            c.peak = Math.round(c.bright ? high[i] - c.ground : c.ground - low[i]);
        }
        Runs k = new Runs(height);
        int[] owner = new int[k.from.length];
        for (int y = 0; y < height; y++) {
            k.row[y] = k.n;
            for (int i = stands.row[y]; i < stands.row[y + 1]; i++) {
                int root = stands.root(i);
                Shape c = standing[root];
                if (c.peak < FAINT || c.count < 3 || c.uneven > 0.8f * c.peak) continue;
                // the strokes of small print are paler than its darkest pixel
                float share = Math.max(SMALL_INK, Math.min(INK, SMALL_INK + (c.h() - 20) * 0.01f));
                int limit = Math.round(c.bright ? c.ground + share * c.peak : c.ground - share * c.peak), from = -1, at = y * width;
                for (int x = stands.from[i]; x <= stands.to[i]; x++) {
                    boolean on = x < stands.to[i] && (c.bright ? (lum[at + x] & 0xFF) >= limit : (lum[at + x] & 0xFF) <= limit);
                    if (on && from < 0) from = x;
                    if (on || from < 0) continue;
                    int id = k.add(from, x);
                    if (id >= owner.length) owner = Arrays.copyOf(owner, id * 2);
                    owner[id] = root;
                    from = -1;
                }
            }
            k.joinAbove(y);
        }
        k.row[height] = k.n;
        Shape[] all = new Shape[k.n];
        shapes = new ArrayList<>();
        for (int y = 0; y < height; y++) {
            for (int i = k.row[y]; i < k.row[y + 1]; i++) {
                int root = k.root(i);
                if (all[root] == null) shapes.add(all[root] = new Shape(root, standing[owner[i]]));
                take(all[root], y, k.from[i], k.to[i]);
            }
        }
        ink = k;
        liftUnderlines();
    }

    /** Adds a stretch of ink to a shape. */
    private void take(Shape c, int y, int from, int to) {
        c.add(y, from, to);
        for (int p = y * width + from, end = y * width + to; p < end; p++) {
            int v = Math.abs((lum[p] & 0xFF) - Math.round(c.ground));
            if (v > c.peak) {
                c.second = c.peak;
                c.peak = v;
            } else if (v > c.second) {
                c.second = v;
            }
        }
    }

    /** The line under a link runs through the tails of g, p and y and makes one shape of them: takes the letters off it. */
    private void liftUnderlines() {
        List<Shape> letters = new ArrayList<>();
        for (int n = shapes.size() - 1; n >= 0; n--) {
            Shape s = shapes.get(n);
            if (s.h() < 7 || s.h() > 200 || s.w() < 1.6f * s.h()) continue;
            int first = -1, last = -1, wide = Math.round(Math.max(1.6f * s.h(), 0.5f * s.w()));
            List<Integer> parts = new ArrayList<>(), at = new ArrayList<>(), line = new ArrayList<>();
            for (int y = s.t; y <= s.b; y++) {
                for (int i = ink.at(y, s.l); i < ink.row[y + 1] && ink.from[i] <= s.r; i++) {
                    if (ink.root(i) != s.id) continue;
                    if (ink.to[i] - ink.from[i] > wide) {
                        if (first < 0) first = y;
                        last = y;
                        line.add(i);
                    } else {
                        parts.add(i);
                        at.add(y);
                    }
                }
            }
            if (first < s.t + s.h() / 2 || last - first >= Math.max(2, s.h() / 5) || parts.isEmpty()) continue;
            for (int i : parts) ink.up[i] = i;
            for (int i : line) ink.up[i] = i;
            for (int a = 0; a < parts.size(); a++) {
                int i = parts.get(a);
                for (int b = a - 1; b >= 0 && at.get(b) >= at.get(a) - 1; b--) {
                    int o = parts.get(b);
                    if (at.get(b) < at.get(a) && ink.from[o] <= ink.to[i] && ink.from[i] <= ink.to[o]) ink.join(i, o);
                }
            }
            shapes.remove(n);
            int begin = letters.size();
            for (int a = 0; a < parts.size(); a++) {
                int i = parts.get(a), root = ink.root(i);
                Shape c = null;
                for (int k = begin; k < letters.size() && c == null; k++) if (letters.get(k).id == root) c = letters.get(k);
                if (c == null) letters.add(c = new Shape(root, s));
                take(c, at.get(a), ink.from[i], ink.to[i]);
            }
        }
        shapes.addAll(letters);
    }

    // ------------------------------------------------------------ lines

    private static final class Row {
        final List<Shape> shapes = new ArrayList<>();
        int l = Integer.MAX_VALUE, t = Integer.MAX_VALUE, r = -1, b = -1, tall;

        void add(Shape s) {
            shapes.add(s);
            l = Math.min(l, s.l);
            t = Math.min(t, s.t);
            r = Math.max(r, s.r);
            b = Math.max(b, s.b);
            tall = Math.max(tall, s.h());
        }
    }

    /**
     * The outline of a button or label and the lines of a table: as high as what they hold, they would be read as
     * one more character of that line. A thin 0 can have a speck inside: a round frame has at least two shapes in it.
     */
    private boolean isFrame(Shape s) {
        if (s.h() < 12 || (long) s.count * 100 > (long) s.w() * s.h() * 40) return false;
        // straight on all four sides, as no letter is
        int left = 0, right = 0, top = 0, bottom = 0;
        for (int y = s.t; y <= s.b; y++) {
            for (int i = ink.at(y, s.l); i < ink.row[y + 1] && ink.from[i] <= s.r; i++) {
                if (ink.root(i) != s.id) continue;
                if (ink.from[i] <= s.l + 1) left++;
                if (ink.to[i] >= s.r) right++;
                if (y <= s.t + 1) top = Math.max(top, ink.to[i] - ink.from[i]);
                if (y >= s.b - 1) bottom = Math.max(bottom, ink.to[i] - ink.from[i]);
            }
        }
        boolean straight = Math.min(left, right) > 0.7f * s.h() && Math.min(top, bottom) > 0.7f * s.w();
        if (straight && (s.h() > 32 || s.w() > 1.3f * s.h())) return true;
        if (!straight && (long) s.count * 100 > (long) s.w() * s.h() * 15) return false;
        // a small B is as straight, but holds nothing
        int inside = straight ? 1 : 0;
        for (Shape o : shapes) {
            if (o.l > s.l && o.r < s.r && o.t > s.t && o.b < s.b && ++inside == 2) return true;
        }
        return false;
    }

    /** An empty tile, a disc or a cell between lines: wide, full and without a gap, as no letter is. As one it would take the words beside it for its accents. */
    private boolean isTile(Shape s) {
        if (Math.min(s.w(), s.h()) < 48 || s.w() * 2 < s.h() || s.count * 4L < s.w() * 3L * s.h()) return false;
        int[] above = new int[s.w()];
        for (int y = s.t; y <= s.b; y++) {
            boolean one = false;
            for (int i = ink.at(y, s.l); i < ink.row[y + 1] && ink.from[i] <= s.r; i++) {
                if (ink.root(i) != s.id) continue;
                if (one) return false;
                one = true;
                for (int x = ink.from[i] - s.l; x < ink.to[i] - s.l; x++) {
                    if (above[x] > 0 && above[x] < y) return false;
                    above[x] = y + 1;
                }
            }
        }
        return true;
    }

    private static final int BAND = 32;

    private static int gap(int a, int b, int c, int d) {
        return Math.max(a, c) - Math.min(b, d) - 1;
    }

    /** Whether a single pixel of ink is the middle of a decimal point in small print, not a speck. */
    private boolean isDot(Shape s) {
        int pale = 0;
        for (int y = Math.max(0, s.t - 1); y <= Math.min(height - 1, s.t + 1); y++) {
            for (int x = Math.max(0, s.l - 1); x <= Math.min(width - 1, s.l + 1); x++) {
                if (Math.abs((lum[y * width + x] & 0xFF) - s.ground) > PALE * s.peak) pale++;
            }
        }
        return pale > 4 || s.peak > 80;
    }

    /** The line under a link has a gap at every g, p and y: what is left of it between the two of "privacy policy" is no underscore. */
    private static boolean isLinePiece(Shape s, List<Shape> bars) {
        for (Shape b : bars) if (Math.abs(s.t - b.t) <= 1 && Math.abs(s.b - b.b) <= 1 && gap(s.l, s.r, b.l, b.r) < 40 && b != s) return true;
        return false;
    }

    /** Puts letters that stand side by side in one row, then gives dots, accents and commas to the row they belong to. */
    private List<Row> findRows() {
        List<Shape> list = new ArrayList<>(), bars = new ArrayList<>();
        for (Shape s : shapes) if (s.w() > 40 && s.h() * 12 < s.w()) bars.add(s);
        for (Shape s : shapes) {
            if (s.w() > 1.5f * s.h() && isLinePiece(s, bars)) continue;
            if (s.h() > 400 || s.count < 2 && !isDot(s) || s.w() > 40 && s.h() * 12 < s.w() || s.h() > 40 && s.w() * 16 < s.h()) continue;
            if (s.w() > 3 * s.h() && s.h() > 12 || isTile(s) || isFrame(s)) continue;
            list.add(s);
        }
        Collections.sort(list, (a, b) -> Integer.compare(a.l, b.l));
        int n = list.size();
        List<List<Integer>> bands = new ArrayList<>();
        for (int i = 0; i <= height / BAND; i++) bands.add(new ArrayList<>());
        // every shape is linked to the two nearest ones left of it that are about as high and at the same height
        long[] links = new long[2 * n];
        int count = 0;
        for (int i = 0; i < n; i++) {
            Shape s = list.get(i);
            long first = Long.MAX_VALUE, second = Long.MAX_VALUE;
            for (int y = s.t / BAND; y <= s.b / BAND; y++) {
                List<Integer> band = bands.get(y);
                for (int k = band.size() - 1; k >= 0; k--) {
                    Shape o = list.get(band.get(k));
                    int tall = Math.max(s.h(), o.h()), flat = Math.min(s.h(), o.h()), gap = Math.max(0, s.l - o.r);
                    if (s.l - o.l > 4 * LARGE) break;
                    if (!s.like(o) || gap > 1.3f * flat || tall > 2.1f * flat || Math.abs(s.b - o.b) > 0.35f * tall || -gap(s.t, s.b, o.t, o.b) * 2 < flat) continue;
                    long link = (long) gap << 40 | (long) i << 20 | band.get(k);
                    if (link == first || link == second) continue;
                    if (link < first) {
                        second = first;
                        first = link;
                    } else if (link < second) {
                        second = link;
                    }
                }
                band.add(i);
            }
            if (first < Long.MAX_VALUE) links[count++] = first;
            if (second < Long.MAX_VALUE) links[count++] = second;
        }
        Arrays.sort(links, 0, count);
        Row[] rows = new Row[n];
        int[] up = new int[n];
        for (int i = 0; i < n; i++) {
            up[i] = i;
            rows[i] = new Row();
            rows[i].add(list.get(i));
        }
        // the nearest first, so that an icon beside two lines cannot make one of them
        for (int i = 0; i < count; i++) {
            int a = root(up, (int) (links[i] >> 20 & 0xFFFFF)), b = root(up, (int) (links[i] & 0xFFFFF));
            if (a == b || -gap(rows[a].t, rows[a].b, rows[b].t, rows[b].b) * 2 < Math.min(rows[a].b - rows[a].t, rows[b].b - rows[b].t)) continue;
            if (rows[a].shapes.size() < rows[b].shapes.size()) {
                int t = a;
                a = b;
                b = t;
            }
            for (Shape s : rows[b].shapes) rows[a].add(s);
            rows[b] = null;
            up[b] = a;
        }
        List<Row> all = new ArrayList<>();
        for (Row r : rows) if (r != null) all.add(r);
        joinRows(all);
        Collections.sort(all, (a, b) -> Integer.compare(b.tall, a.tall));
        List<Row> out = new ArrayList<>();
        List<Shape> marks = new ArrayList<>();
        for (Row r : all) {
            boolean small = false;
            for (Row o : out) {
                if (o.tall < r.tall) break;
                if (r.t > o.b + o.tall || r.b < o.t - o.tall) continue;
                if (r.shapes.size() == 1 ? !isMark(r.shapes.get(0), o) : o.tall < 1.5f * r.tall) continue;
                // small print beside large figures is a line of its own
                if (r.tall * 4 > o.tall && r.shapes.size() > 1 && (o.shapes.size() == 1 || r.b > (o.t + o.b) / 2) || r.shapes.size() > 2 && (r.tall * 5 > o.tall || !dots(r)) && !accents(r, o)) continue;
                if (hosts(o, r.l, r.t, r.r, r.b, r.shapes.get(0))) {
                    small = true;
                    break;
                }
            }
            if (small) marks.addAll(r.shapes);
            else out.add(r);
        }
        Collections.sort(marks, (a, b) -> Integer.compare(a.l, b.l));
        for (Shape m : marks) {
            Row best = null;
            float near = Float.MAX_VALUE;
            for (Row o : out) {
                if (m.t > o.b + o.tall || m.b < o.t - o.tall || !isMark(m, o) || !hosts(o, m.l, m.t, m.r, m.b, m)) continue;
                float far = Math.max(0, gap(m.t, m.b, o.t, o.b)) + 2 * Math.max(0, gap(m.l, m.r, o.l, o.r)) + 0.15f * o.tall;
                if (far < near) {
                    near = far;
                    best = o;
                }
            }
            if (best == null) {
                Row r = new Row();
                r.add(m);
                out.add(r);
            } else {
                int t = best.t, b = best.b;
                best.add(m);
                best.t = Math.min(t, m.h() * 4 > best.tall ? m.t : t);
                best.b = b;
            }
        }
        // a dot between two words is no letter to link them by, but belongs to one of them now
        joinRows(out);
        return out;
    }

    /** Makes one row of two that stand side by side on one base line, a wide space apart. */
    private static void joinRows(List<Row> out) {
        Collections.sort(out, (a, b) -> Integer.compare(a.l, b.l));
        for (int i = 0; i < out.size(); i++) {
            Row a = out.get(i);
            for (int k = i + 1; k < out.size(); k++) {
                Row b = out.get(k);
                int flat = Math.min(a.tall, b.tall), tall = Math.max(a.tall, b.tall);
                if (b.l > a.r + 1.3f * tall) {
                    if (b.l > a.r + 2f * a.tall) break;
                    continue;
                }
                if (b.l < a.r || tall > 1.7f * flat || Math.abs(a.b - b.b) > 0.35f * tall || !a.shapes.get(0).like(b.shapes.get(0))) continue;
                int t = Math.min(a.t, b.t), end = Math.max(a.b, b.b);
                for (Shape s : b.shapes) a.add(s);
                a.t = t;
                a.b = end;
                out.remove(k);
                k = i;
            }
        }
    }

    /** Whether a shape is small enough to be a dot, an accent or a raised figure of a row, and no speck. */
    private static boolean isMark(Shape m, Row o) {
        if (o.tall > 14 * Math.max(m.w(), m.h())) return false;
        if (o.tall >= 1.5f * m.h()) {
            // a single character beside an icon is no mark of it: it stands lower than a raised figure, higher than a comma, and on nothing
            if (m.h() * 12 <= 5 * o.tall || m.t + m.b <= o.t + o.b - o.tall / 5 || m.t * 2 > o.t + o.b) return true;
            for (Shape s : o.shapes) if (gap(m.l, m.r, s.l, s.r) < 0) return true;
            return false;
        }
        // a g or y between letters without tails ends far below them
        int low = m.l > o.l && gap(m.l, m.r, o.l, o.r) < 0.3f * o.tall ? Math.round(0.4f * o.tall) : 1;
        return m.t >= o.t - 1 && m.b <= o.b + low;
    }

    private static boolean dots(Row r) {
        for (Shape s : r.shapes) if (s.count * 10 < s.w() * s.h() * 6 || s.w() > 2 * s.h() || s.h() > 2 * s.w()) return false;
        return true;
    }

    /** Whether every shape of a row stands on a letter of another one, as in "déjà". */
    private static boolean accents(Row r, Row o) {
        if (r.tall * 3 > o.tall || r.b > (o.t + o.b) / 2 || r.t < o.t - 0.15f * o.tall) return false;
        for (Shape s : r.shapes) {
            boolean on = false;
            for (Shape p : o.shapes) on |= gap(s.l, s.r, p.l, p.r) < 0 && p.t > s.b;
            if (!on) return false;
        }
        return true;
    }

    private static boolean hosts(Row o, int l, int t, int r, int b, Shape s) {
        if (!o.shapes.get(0).like(s) || gap(l, r, o.l, o.r) > o.tall * 1.3f) return false;
        int y = (t + b) / 2;
        // the dot of a ! that stands alone is far below the stroke
        boolean under = o.shapes.size() == 1 && l >= o.l - 1 && r <= o.r + 1;
        return y >= o.t - o.tall * 0.45f && y <= o.b + o.tall * (under ? 0.55f : 0.35f);
    }

    private static int root(int[] up, int i) {
        while (up[i] != i) i = up[i] = up[up[i]];
        return i;
    }

    // ------------------------------------------------------------ glyphs

    /** Pieces of a row from left to right that are read as one glyph. */
    private static final class Glyph {
        final List<Shape> parts = new ArrayList<>();
        final Shape box = new Shape();
        float left, right, top, bottom;
        float[] cover;
        /** The chance of every character. */
        float[] p;
        char ch = '?';
        float sure;
        /** The place of the first and last column when it was cut out of a wider shape. */
        int from = Integer.MIN_VALUE, to = Integer.MAX_VALUE;

        void add(Shape s) {
            parts.add(s);
            box.add(s);
            box.ground = s.ground;
            box.bright = s.bright;
            cover = null;
        }
    }

    private static final int GW = OcrTemplates.GRID_W, GH = OcrTemplates.GRID_H, IN = GW * GH + 4;

    /** How much of every pixel around the glyph is covered by it, 0 to 1. */
    private float[] cover(Glyph g) {
        Shape s = g.box;
        int l = s.l - 1, t = s.t - 1, w = s.w() + 2, h = s.h() + 2, peak = Math.max(1, s.second > 0 ? s.second : s.peak);
        float[] a = new float[w * h];
        for (int y = Math.max(0, t); y <= Math.min(height - 1, t + h - 1); y++) {
            for (int x = Math.max(Math.max(l, g.from), 0); x <= Math.min(Math.min(width - 1, g.to), l + w - 1); x++) {
                float v = (lum[y * width + x] & 0xFF) - s.ground;
                v = (s.bright ? v : -v) / peak;
                if (v >= 0.04f) a[(y - t) * w + x - l] = Math.min(1f, v);
            }
            // the ink of its neighbours is not part of it
            for (int i = ink.at(y, l); i < ink.row[y + 1] && ink.from[i] < l + w; i++) {
                int root = ink.root(i);
                boolean own = false;
                for (Shape p : g.parts) own |= p.id == root;
                if (!own) for (int x = Math.max(l, ink.from[i]); x < Math.min(l + w, ink.to[i]); x++) a[(y - t) * w + x - l] = 0f;
            }
        }
        return a;
    }

    private static final float PALE = 0.22f;

    /** Whether a row above or below a glyph has more of it: in small print the dot of an i is too pale to count as ink. */
    private boolean isFaint(Glyph g, int y) {
        if (y < 0 || y >= height) return false;
        Shape s = g.box;
        float limit = PALE * Math.max(1, s.second > 0 ? s.second : s.peak);
        for (int x = Math.max(s.l, g.from); x <= Math.min(s.r, g.to); x++) {
            float v = (lum[y * width + x] & 0xFF) - s.ground;
            if ((s.bright ? v : -v) < limit) continue;
            int i = ink.at(y, x);
            if (i >= ink.row[y + 1] || ink.from[i] > x) return true;
        }
        return false;
    }

    /** Finds the edges of a glyph to a part of a pixel. */
    private void trace(Glyph g) {
        if (g.cover != null) return;
        int rows = Math.max(1, g.box.h() * 2 / 5);
        for (int k = 0; k < rows && isFaint(g, g.box.t - 1); k++) g.box.t--;
        for (int k = 0; k < rows && isFaint(g, g.box.b + 1); k++) g.box.b++;
        int w = g.box.w() + 2, h = g.box.h() + 2;
        float[] a = g.cover = cover(g);
        float l0 = 0, l1 = 0, r0 = 0, r1 = 0, t0 = 0, t1 = 0, b0 = 0, b1 = 0;
        for (int y = 1; y < h - 1; y++) {
            l0 = Math.max(l0, a[y * w]);
            l1 = Math.max(l1, a[y * w + 1]);
            r1 = Math.max(r1, a[y * w + w - 2]);
            r0 = Math.max(r0, a[y * w + w - 1]);
        }
        for (int x = 1; x < w - 1; x++) {
            t0 = Math.max(t0, a[x]);
            t1 = Math.max(t1, a[w + x]);
            b1 = Math.max(b1, a[(h - 2) * w + x]);
            b0 = Math.max(b0, a[(h - 1) * w + x]);
        }
        g.left = g.box.l + 1 - l1 - l0;
        g.right = g.box.r + r1 + r0;
        g.top = g.box.t + 1 - t1 - t0;
        g.bottom = g.box.b + b1 + b0;
    }

    /** What the net sees of a glyph: its picture stretched to the grid, and where it stands. */
    private float[] look(Glyph g, float base, float cap) {
        trace(g);
        int w = g.box.w() + 2, h = g.box.h() + 2;
        float[] a = g.cover, in = new float[IN];
        float l = g.left - g.box.l + 1, t = g.top - g.box.t + 1, gw = g.right - g.left, gh = g.bottom - g.top;
        in[IN - 4] = (base - g.top) / cap;
        in[IN - 3] = (base - g.bottom) / cap;
        in[IN - 2] = gw / cap;
        in[IN - 1] = gh / cap;
        if (gw < 0.35f * gh) {
            l += (gw - 0.35f * gh) / 2;
            gw = 0.35f * gh;
        }
        if (gh < 0.35f * gw) {
            t += (gh - 0.35f * gw) / 2;
            gh = 0.35f * gw;
        }
        float cw = gw / GW, ch = gh / GH;
        float[] mid = new float[GH * w];
        for (int gy = 0; gy < GH; gy++) {
            float y0 = t + gy * ch, y1 = y0 + ch;
            for (int y = Math.max(0, (int) y0); y < Math.min(h, y1); y++) {
                float part = (Math.min(y1, y + 1) - Math.max(y0, y)) / ch;
                for (int x = 0; x < w; x++) mid[gy * w + x] += part * a[y * w + x];
            }
        }
        for (int gx = 0; gx < GW; gx++) {
            float x0 = l + gx * cw, x1 = x0 + cw;
            for (int x = Math.max(0, (int) x0); x < Math.min(w, x1); x++) {
                float part = (Math.min(x1, x + 1) - Math.max(x0, x)) / cw;
                for (int gy = 0; gy < GH; gy++) in[gy * GW + gx] += part * mid[gy * w + x];
            }
        }
        return in;
    }

    // ------------------------------------------------------------ the net

    private static final class Net {
        final float[][] w, b;
        final char[] chars;

        Net() {
            StringBuilder s = new StringBuilder();
            for (String chunk : OcrTemplates.CHUNKS) s.append(chunk);
            byte[] raw = Base64.getDecoder().decode(s.toString());
            int[] size = OcrTemplates.LAYERS;
            chars = OcrTemplates.CHARS.toCharArray();
            w = new float[size.length - 1][];
            b = new float[size.length - 1][];
            int at = 0;
            for (int k = 0; k + 1 < size.length; k++) {
                w[k] = new float[size[k] * size[k + 1]];
                b[k] = new float[size[k + 1]];
                for (int i = 0; i < w[k].length; i++) w[k][i] = raw[at++] * OcrTemplates.SCALE[2 * k];
                for (int i = 0; i < b[k].length; i++) b[k][i] = raw[at++] * OcrTemplates.SCALE[2 * k + 1];
            }
        }

        /** The chance of every character; the last one stands for no character at all. */
        float[] ask(float[] in) {
            for (int k = 0; k < w.length; k++) {
                float[] out = b[k].clone(), m = w[k];
                for (int i = 0; i < in.length; i++) {
                    float v = in[i];
                    if (v == 0f) continue;
                    for (int o = 0, at = i * out.length; o < out.length; o++) out[o] += v * m[at + o];
                }
                if (k + 1 < w.length) for (int o = 0; o < out.length; o++) if (out[o] < 0f) out[o] = 0f;
                in = out;
            }
            float top = Float.NEGATIVE_INFINITY, sum = 0;
            for (float v : in) top = Math.max(top, v);
            for (int i = 0; i < in.length; i++) sum += in[i] = (float) Math.exp(in[i] - top);
            for (int i = 0; i < in.length; i++) in[i] /= sum;
            return in;
        }
    }

    private static Net net;

    private static synchronized Net net() {
        if (net == null) net = new Net();
        return net;
    }

    private static int best(float[] p) {
        int k = 0;
        for (int i = 1; i < p.length - 1; i++) if (p[i] > p[k]) k = i;
        return k;
    }

    private Result read() {
        findPlain(ROOM);
        for (int room = ROOM - 3; room > 2 && groundArea() * 5 < lum.length; room -= 2) findPlain(room);
        findStanding();
        if (dropLargeLetters()) findStanding();
        findInk();
        if (shapes.size() > MAX_SHAPES) {
            truncated = true;
            Collections.sort(shapes, (a, b) -> Integer.compare(b.count, a.count));
            shapes = new ArrayList<>(shapes.subList(0, MAX_SHAPES));
        }
        List<Row> rows = findRows();
        Collections.sort(rows, (a, b) -> a.t != b.t ? Integer.compare(a.t, b.t) : Integer.compare(a.l, b.l));
        List<Line> lines = new ArrayList<>();
        for (Row r : rows) {
            if (lines.size() >= MAX_LINES) {
                truncated = true;
                break;
            }
            readRow(r, lines);
            if (asked > MAX_ASKED) {
                truncated = true;
                break;
            }
        }
        return new Result(lines, truncated);
    }

    private void readRow(Row row, List<Line> out) {
        if (row.tall < 5) return;
        Collections.sort(row.shapes, (a, b) -> Integer.compare(a.l, b.l));
        List<Glyph> glyphs = new ArrayList<>();
        for (Shape s : row.shapes) {
            Glyph g = null;
            for (int i = glyphs.size() - 1; i >= Math.max(0, glyphs.size() - 4) && g == null; i--) {
                Shape o = glyphs.get(i).box;
                int over = -gap(s.l, s.r, o.l, o.r), narrow = Math.min(s.w(), o.w());
                if (over * 2 > narrow || over * 3 >= narrow && over > 0 && Math.min(s.h(), o.h()) * 3 < row.tall && gap(s.t, s.b, o.t, o.b) >= 0) g = glyphs.get(i);
            }
            if (g == null) glyphs.add(g = new Glyph());
            g.add(s);
        }
        float[] at = measure(row, glyphs);
        mend(glyphs, at[0], at[1]);
        write(glyphs, at[1], out);
    }

    /** The base line and the height of the capitals: where most glyphs end and where the tall ones begin. Asks the net on the way. */
    private float[] measure(Row row, List<Glyph> glyphs) {
        int[] ends = new int[row.b - row.t + 2 + row.tall], tops = new int[ends.length];
        List<Glyph> tall = new ArrayList<>();
        for (Glyph g : glyphs) {
            trace(g);
            if (g.box.h() * 2.6f < row.tall) continue;
            tall.add(g);
            ends[Math.max(0, Math.min(ends.length - 1, g.box.b - row.t))]++;
        }
        int tol = Math.max(1, Math.round(row.tall * 0.05f)), end = peak(ends, tol, 0, ends.length), highest = 0, n = 0;
        // in "happy" most letters end below the base line
        int up = peak(ends, tol, Math.max(0, end - Math.round(0.35f * row.tall)), Math.max(0, end + 1 - Math.max(3, Math.round(0.15f * row.tall))));
        if (up < end && around(ends, up, tol) * 2 >= around(ends, end, tol)) end = up;
        end += row.t;
        float base = 0;
        for (Glyph g : tall) {
            if (Math.abs(g.box.b - end) <= tol) {
                base += g.bottom;
                n++;
            }
            int h = Math.max(0, Math.min(tops.length - 1, end + 1 - g.box.t));
            tops[h]++;
            highest = Math.max(highest, h);
        }
        base = n == 0 ? end + 1 : base / n;
        int least = (int) Math.ceil(highest * 0.82f), high = peak(tops, tol, least, highest + 1);
        float cap = 0;
        n = 0;
        boolean even = true;
        for (Glyph g : tall) {
            int h = end + 1 - g.box.t;
            if (Math.abs(h - high) <= tol && h >= least) {
                cap += base - g.top;
                n++;
            } else if (base - g.top < 0.85f * high) {
                even = false;
            }
        }
        cap = Math.max(4, n == 0 ? highest : cap / n);
        List<float[]> tries = new ArrayList<>();
        tries.add(new float[] {base, cap});
        // letters of one height can be capitals or small ones
        if (even) tries.add(new float[] {base, cap / 0.73f});
        // one that stands out can be a capital with an accent
        for (Glyph g : tall) if (!even && n * 4 <= tall.size() && tries.size() < 2 && Math.abs(base - g.top - cap / 1.27f) < 0.05f * cap) tries.add(new float[] {base, cap / 1.27f});
        // in a short word such as "jpg" every letter can have a tail
        if (tall.size() < 4) tries.add(new float[] {base - (even ? 0.25f : 0.19f) * cap, cap * (even ? 1.03f : 0.78f)});
        List<float[]> seen = new ArrayList<>();
        float most = Float.NEGATIVE_INFINITY, first = 0;
        float[] best = null;
        anyCase = false;
        for (float[] t : tries) {
            float sum = best == null ? 0.3f : even || t[0] < base ? 0 : 0.3f - 0.25f * glyphs.size();
            List<float[]> said = new ArrayList<>();
            for (Glyph g : glyphs) {
                // two letters that touch are read as nothing yet and say little about the height
                sum += Math.max(-2.5f, judge(g, t[0], t[1])) - astray(g, t[0], t[1]);
                said.add(g.p);
            }
            // "sos" and "SOS" look the same when nothing of another height stands beside them
            if (best == null) first = sum - 0.3f;
            else if (t == tries.get(1) && even) anyCase = Math.abs(sum - first) < 0.3f && first > -0.3f * glyphs.size();
            if (sum > most) {
                most = sum;
                best = t;
                seen = said;
            }
            if (!even && most > 0.3f - 0.08f * glyphs.size()) break;
        }
        for (int i = 0; i < glyphs.size(); i++) glyphs.get(i).p = seen.get(i);
        return best;
    }

    /** How badly a glyph stands where the character it looks like begins and ends. */
    private static float astray(Glyph g, float base, float cap) {
        int k = 4 * best(g.p);
        float top = (base - g.top) / cap - (OcrTemplates.EDGES.charAt(k + 2) - 64) / 100f, low = (base - g.bottom) / cap - (OcrTemplates.EDGES.charAt(k + 3) - 64) / 100f;
        return 4 * Math.max(0, Math.max(Math.abs(top), Math.abs(low)) - 0.1f);
    }

    /** Where most of the counted values lie together; the first such place. */
    private static int peak(int[] n, int tol, int from, int to) {
        int best = from, most = -1;
        for (int y = from; y < to; y++) {
            int sum = 0;
            for (int k = Math.max(from, y - tol); k <= Math.min(to - 1, y + tol); k++) sum += n[k];
            if (sum > most || sum == most && y - best <= tol && n[y] > n[best]) {
                most = sum;
                best = y;
            }
        }
        return best;
    }

    private static int around(int[] n, int y, int tol) {
        int sum = 0;
        for (int k = Math.max(0, y - tol); k <= Math.min(n.length - 1, y + tol); k++) sum += n[k];
        return sum;
    }

    private static final float FINE = 0.85f;

    /** Joins the parts of a broken glyph and cuts letters that touch each other. */
    private void mend(List<Glyph> glyphs, float base, float cap) {
        for (int i = 0; i < glyphs.size(); i++) {
            Glyph join = null;
            int upTo = 0;
            float sum = score(glyphs.get(i)), low = sum;
            for (int k = i + 1; k < glyphs.size() && k < i + 4; k++) {
                if (glyphs.get(k).box.l - glyphs.get(k - 1).box.r > Math.max(3, 0.2f * cap)) break;
                sum += score(glyphs.get(k));
                low = Math.min(low, score(glyphs.get(k)));
                // the parts of a % are well read, too: as a degree sign, a stroke and an o
                boolean percent = OcrTemplates.CHARS.charAt(best(glyphs.get(i).p)) == '\u00B0';
                if (low > Math.log(FINE) && !percent) continue;
                Glyph g = new Glyph();
                for (int j = i; j <= k; j++) for (Shape s : glyphs.get(j).parts) g.add(s);
                if (g.box.w() > 1.5f * cap) break;
                float now = judge(g, base, cap);
                if (now - 0.4f > sum || percent && now > Math.log(FINE) && OcrTemplates.CHARS.charAt(best(g.p)) == '%') {
                    join = g;
                    upTo = k;
                    sum = score(g);
                }
            }
            if (join == null) continue;
            glyphs.set(i, join);
            glyphs.subList(i + 1, upTo + 1).clear();
        }
        for (int i = 0; i < glyphs.size(); i++) {
            Glyph g = glyphs.get(i);
            if (g.box.w() < 0.3f * cap || g.p[best(g.p)] > (g.box.w() < 1.3f * cap ? FINE : 0.97f)) continue;
            List<Glyph> parts = cut(g, base, cap);
            if (parts == null) continue;
            glyphs.remove(i);
            glyphs.addAll(i, parts);
            i += parts.size() - 1;
        }
    }

    private static final int[] BARS = {OcrTemplates.CHARS.indexOf('l'), OcrTemplates.CHARS.indexOf('I'), OcrTemplates.CHARS.indexOf('|')};

    private static float score(Glyph g) {
        float[] p = g.p;
        int k = best(p);
        // a bar is well read, though it may be one of three characters
        float sum = p[k];
        if (k == BARS[0] || k == BARS[1] || k == BARS[2]) sum = p[BARS[0]] + p[BARS[1]] + p[BARS[2]];
        return (float) Math.log(Math.max(1e-6f, sum));
    }

    /** The best way to cut a shape where it is thin into glyphs, or null when it reads better in one piece. */
    private List<Glyph> cut(Glyph g, float base, float cap) {
        int w = g.box.w() + 2, h = g.box.h() + 2, n = 1;
        trace(g);
        float[] a = g.cover, sum = new float[w];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) sum[x] += a[y * w + x];
        int[] at = new int[w + 2];
        int apart = Math.max(2, Math.round(cap * 0.08f));
        for (int x = 3; x < w - 3; x++) {
            if (sum[x] > sum[x - 1] || sum[x] >= sum[x + 1] && sum[x + 1] < sum[x] || sum[x] > 0.62f * cap) continue;
            if (n > 1 && x - at[n - 1] < apart) {
                if (sum[x] < sum[at[n - 1]]) at[n - 1] = x;
                continue;
            }
            at[n++] = x;
        }
        if (n == 1 || n > 60) return null;
        at[0] = 1;
        at[n] = w - 1;
        float[] best = new float[n + 1];
        Glyph[] by = new Glyph[n + 1];
        int[] from = new int[n + 1];
        for (int j = 1; j <= n; j++) {
            best[j] = Float.NEGATIVE_INFINITY;
            for (int i = j - 1; i >= 0; i = i > 0 && i < j - 6 ? 0 : i - 1) {
                int wide = at[j] - at[i];
                if (wide > 1.35f * cap && i < j - 1 && (i > 0 || j < n)) continue;
                Glyph p = piece(g, a, w, h, at[i], at[j]);
                if (p == null) continue;
                float s = best[i] + (i == 0 && j == n ? score(g) : judge(p, base, cap)) - (j < n ? 0.4f : 0f);
                if (s > best[j]) {
                    best[j] = s;
                    by[j] = p;
                    from[j] = i;
                }
            }
            if (by[j] == null) return null;
        }
        if (from[n] == 0) return null;
        List<Glyph> out = new ArrayList<>();
        for (int j = n; j > 0; j = from[j]) out.add(0, by[j]);
        return out;
    }

    /** The columns from (inclusive) to (exclusive) of a glyph whose cover is a. */
    private static Glyph piece(Glyph g, float[] a, int w, int h, int from, int to) {
        Glyph p = new Glyph();
        p.parts.addAll(g.parts);
        for (int y = 0; y < h; y++) {
            for (int x = from; x < to; x++) if (a[y * w + x] >= INK) p.box.add(g.box.t - 1 + y, g.box.l - 1 + x, g.box.l + x);
        }
        if (p.box.count < 2) return null;
        p.box.ground = g.box.ground;
        p.box.bright = g.box.bright;
        p.box.peak = g.box.peak;
        p.box.second = g.box.second;
        if (from > 1) p.from = g.box.l - 1 + from;
        if (to < w - 1) p.to = g.box.l - 2 + to;
        return p;
    }

    /** Figures are often all as wide as a 0, and then a 1 has more room beside it than usual. */
    private static final float ONE = 0.08f;

    private static final float WIDE = 0.45f;

    private void write(List<Glyph> glyphs, float cap, List<Line> out) {
        // two strokes side by side are one quotation mark
        String chars = OcrTemplates.CHARS;
        int single = chars.indexOf('\''), twin = chars.indexOf('"');
        for (int i = 0; i + 1 < glyphs.size(); i++) {
            Glyph a = glyphs.get(i), b = glyphs.get(i + 1);
            if (best(a.p) != single || best(b.p) != single || b.left - a.right > 0.22f * cap) continue;
            a.add(b.box);
            a.right = b.right;
            a.p[twin] = Math.min(a.p[single], b.p[single]);
            a.p[single] = 0;
            glyphs.remove(i + 1);
        }
        int n = glyphs.size();
        float[] free = new float[n], sorted = new float[Math.max(0, n - 1)];
        for (int i = 1; i < n; i++) {
            Glyph a = glyphs.get(i - 1), b = glyphs.get(i);
            free[i] = (b.left - a.right) / cap;
            char x = chars.charAt(best(a.p)), y = chars.charAt(best(b.p));
            sorted[i - 1] = free[i] -= (x == '1' && kind(y) == 2 || y == '1' && kind(x) == 2 ? ONE : x == '1' ? ONE / 2 : ".,:;!?%".indexOf(y) >= 0 ? 0.12f : 0f) + (OcrTemplates.EDGES.charAt(4 * best(a.p) + 1) + OcrTemplates.EDGES.charAt(4 * best(b.p)) - 128) / 100f;
        }
        Arrays.sort(sorted);
        // widely set text has wide gaps in its words, too; where the gaps fall into two kinds the limit is between them
        float step = n > 12 ? 0.055f : 0.1f, low = cap < 14 ? 0.11f : 0.08f, space = 0.2f + (n < 8 ? 0 : Math.max(0, Math.min(WIDE, sorted[(n - 1) / 3])));
        for (int i = 1; i < n - 1 && n > 4; i++) {
            float mid = (sorted[i] + sorted[i - 1]) / 2;
            if (mid < low || mid > 0.32f || sorted[i] - sorted[i - 1] < step) continue;
            step = sorted[i] - sorted[i - 1];
            space = mid;
        }
        float pitch = pitch(glyphs);
        for (int i = 1; i < n && pitch > 0; i++) {
            Glyph a = glyphs.get(i - 1), b = glyphs.get(i);
            if (free[i] <= 1.4f) free[i] = b.left + b.right - a.left - a.right > 3 * pitch ? 1 : 0;
        }
        List<Glyph> word = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        Shape box = new Shape();
        float sum = 0;
        int count = 0;
        boolean read = false;
        for (int i = 0; i <= n; i++) {
            boolean end = i == n || i > 0 && free[i] > 1.4f;
            if (end || free[i] > space) {
                spell(word, cap);
                // 5 l of milk
                if (!word.isEmpty() && word.get(0).ch == 'I' && (word.size() == 1 || kind(word.get(1).ch) == 3) && text.length() > 0 && kind(text.charAt(text.length() - 1)) == 2) word.get(0).ch = 'l';
                if (text.length() > 0 && !word.isEmpty()) text.append(' ');
                float least = 1;
                for (Glyph g : word) {
                    least = Math.min(least, g.sure);
                    read |= word.size() > 1 || g.ch != '?' || g.sure > 0.3f;
                    if (g.ch >= '\uFB00') text.append(JOINED[g.ch - '\uFB00']);
                    else text.append(g.ch);
                    box.add(g.box);
                }
                sum += least * word.size();
                count += word.size();
                word.clear();
            }
            if (end && count > 0) {
                // signs that stand apart and are none are icons or dots; side by side they can be a word in letters it does not know
                if (read) out.add(new Line(text.toString(), box.l, box.t, box.r + 1, box.b + 1, sum / count * (anyCase ? 0.88f : 1f)));
                text.setLength(0);
                box = new Shape();
                sum = count = 0;
                read = false;
            }
            if (i < n) word.add(glyphs.get(i));
        }
    }

    /** The distance from glyph to glyph in a monospaced line, else 0. */
    private static float pitch(List<Glyph> glyphs) {
        int n = glyphs.size() - 1, same = 0, wide = 0;
        if (n < 3) return 0;
        float[] far = new float[n];
        float broad = 0;
        for (Glyph g : glyphs) broad = Math.max(broad, g.right - g.left);
        for (int i = 0; i < n; i++) far[i] = (glyphs.get(i + 1).left + glyphs.get(i + 1).right - glyphs.get(i).left - glyphs.get(i).right) / 2;
        float[] order = far.clone();
        Arrays.sort(order);
        float pitch = order[n * 2 / 5];
        for (float f : far) {
            float off = Math.abs(f - pitch * Math.max(1, Math.round(f / pitch)));
            if (off < 0.11f * pitch + 0.6f) same++;
            else if (off > 0.2f * pitch) return 0;
            if (f > 0.75f * pitch) wide++;
        }
        return same * 10 >= n * 9 && wide * 20 >= n * 19 && broad > 0.7f * pitch && broad < 1.1f * pitch ? pitch : 0;
    }

    // ------------------------------------------------------------ what the letters beside it tell about a letter

    private static final int CHOICES = 5;
    /** What the letters from U+FB00 on stand for. */
    private static final String[] JOINED = {"ff", "fi", "fl", "ffi", "ffl"};

    /** Picks for every glyph of a word the character that fits its shape and its neighbours: a letter among letters, a digit among digits. */
    private static void spell(List<Glyph> word, float cap) {
        int n = word.size(), signs = 0;
        if (n == 0) return;
        String chars = OcrTemplates.CHARS;
        char[][] c = new char[n][CHOICES];
        float[][] own = new float[n][CHOICES], best = new float[n][CHOICES];
        int[][] from = new int[n][CHOICES];
        for (int i = 0; i < n; i++) {
            float[] p = word.get(i).p;
            if (cap < 14) {
                // in small print the dot of an i can look like any accent
                p = p.clone();
                for (int q = 0; q < ACCENTS.length(); q++) p[chars.indexOf('i')] += 0.3f * p[chars.indexOf(ACCENTS.charAt(q))];
            }
            for (int k = 0; k < CHOICES; k++) {
                int m = -1;
                for (int q = 0; q < p.length - 1; q++) {
                    boolean used = false;
                    for (int u = 0; u < k; u++) used |= c[i][u] == chars.charAt(q);
                    if (!used && (m < 0 || p[q] > p[m])) m = q;
                }
                c[i][k] = chars.charAt(m);
                own[i][k] = (float) Math.log(p[m] + 1e-5f);
            }
            // a plain bar can be any of these in some font: its shape says little, what stands beside it says more
            float bar = 1e-5f, line = 0;
            for (int k = 0; k < CHOICES; k++) if ("lI|".indexOf(c[i][k]) >= 0) bar += Math.exp(own[i][k]);
            for (int k = 0; k < CHOICES; k++) if (c[i][k] == '|') line = (float) Math.exp(own[i][k]) / bar;
            for (int k = 0; k < CHOICES && line < 0.5f; k++) {
                if (c[i][k] == 'l' || c[i][k] == 'I') own[i][k] = (float) (0.75 * Math.log(bar) + 0.25 * own[i][k]);
            }
        }
        for (int i = 0; i < n; i++) {
            boolean after = i > 1 && c[i - 1][0] == '\'' && kind(c[i - 2][0]) < 2, before = i + 2 < n && c[i + 1][0] == '\'' && VOWELS.indexOf(c[i + 2][0]) >= 0;
            // l'eau, but I'm; and what follows such a mark is small: I'll
            for (int k = 0; k < CHOICES; k++) if (c[i][k] == 'I' && (after || before) || c[i][k] == 'l' && i + 2 < n && c[i + 1][0] == '\'' && !before) own[i][k] -= 3f;
        }
        for (int i = 0; i < n; i++) {
            for (int k = 0; k < CHOICES; k++) {
                char next = i + 1 < n ? c[i + 1][0] : ' ';
                best[i][k] = i == 0 ? fits(' ', c[i][k], next, i) : Float.NEGATIVE_INFINITY;
                for (int q = 0; i > 0 && q < CHOICES; q++) {
                    float s = best[i - 1][q] + fits(c[i - 1][q], c[i][k], next, i) - (i > 1 && kind(c[i][k]) == 1 && kind(c[i - 1][q]) == 3 && kind(c[i - 2][0]) == 2 ? 1.5f : 0f);
                    if (s > best[i][k]) {
                        best[i][k] = s;
                        from[i][k] = q;
                    }
                }
                best[i][k] += own[i][k];
            }
        }
        int k = 0;
        for (int q = 1; q < CHOICES; q++) if (best[n - 1][q] > best[n - 1][k]) k = q;
        for (int i = n - 1; i >= 0; i--) {
            Glyph g = word.get(i);
            float p = 0, junk = g.p[g.p.length - 1];
            for (int q = 0; q < CHOICES; q++) if (q == k || alike(c[i][q], c[i][k])) p += g.p[chars.indexOf(c[i][q])];
            g.sure = p;
            g.ch = c[i][k];
            if (p < 0.25f || junk > 0.7f) signs++;
            k = from[i][k];
        }
        // one letter of a word that is hard to see is better guessed than left out; more of them, or one alone, are no text
        for (Glyph g : word) if ((g.sure < 0.25f || g.p[g.p.length - 1] > 0.7f) && (signs * 4 > n || g.sure < 0.03f)) g.ch = '?';
        // the neighbours tell an l from an I or a 1 in a word or a number, but not in a code such as "0Il1", nor in "AI"
        int letters = 0, digits = 0;
        for (Glyph g : word) {
            if (kind(g.ch) == 2) digits++;
            else if (kind(g.ch) < 2) letters++;
        }
        for (int i = 0; i < n && letters > 0; i++) {
            Glyph g = word.get(i);
            boolean bar = g.ch == 'l' || g.ch == 'I';
            char beside = n == 2 ? word.get(1 - i).ch : ' ';
            if (digits == 0 ? !bar || "lI".indexOf(beside) < 0 && (i == 0 || kind(beside) != 1) : !bar && "O0o1".indexOf(g.ch) < 0) continue;
            float p = g.p[chars.indexOf(g.ch)];
            if (g.ch == 'l' && i > 0 && kind(word.get(i - 1).ch) == 0) p += g.p[BARS[1]];
            g.sure = Math.min(g.sure, p);
        }
    }

    private static final String ACCENTS = "\u00EC\u00ED\u00EE\u00EF";

    private static boolean alike(char a, char b) {
        for (String s : new String[] {"lI|1", "O0o", "cC", "sS5", "vV", "wW", "xX×", "zZ2", "'`", ".·"}) if (s.indexOf(a) >= 0 && s.indexOf(b) >= 0) return true;
        return false;
    }

    private static int kind(char c) {
        return c >= '0' && c <= '9' ? 2 : Character.isUpperCase(c) ? 1 : Character.isLowerCase(c) ? 0 : 3;
    }

    /** From (row) to (column): small letter, capital, digit, anything else. */
    private static final float[][] STEPS = {{0f, -4f, -3f, -0.5f}, {-0.3f, -0.3f, -1.5f, -0.5f}, {-2f, -1.5f, 0f, -0.5f}, {-0.3f, -0.3f, -0.3f, -0.5f}};

    private static final String VOWELS = "aeiouyàáâãäåæèéêëìíîïòóôõöøùúûü";

    /** How well a character goes between two others; at: its place in the word. */
    private static float fits(char before, char c, char next, int at) {
        float s = STEPS[kind(before)][kind(c)];
        boolean vowel = VOWELS.indexOf(next) >= 0;
        // small print: "flrst", "Kltchen", "KÍtchen"
        if ((c == '\uFB02' || c == 'l' && before == 'f') && !vowel && next != ' ') s -= 3f;
        if (c == 'l' && at == 1 && kind(before) < 2 && before != 'f' && VOWELS.indexOf(Character.toLowerCase(before)) < 0 && kind(next) == 0 && !vowel) s -= 2f;
        if (kind(c) == 1 && kind(before) == 1 && kind(next) == 0) s -= 1f;
        if (c > 0xBF && c != '×') s -= 1.5f;
        if (kind(before) == 3) {
            if (c == 'l' && !vowel) s -= 2f;
            if (c == 'I' && vowel) s -= 2f;
        } else if (c == 'I' && (kind(next) == 0 || next == 'I')) {
            s -= 1f;
        }
        return s;
    }

    private int asked;
    /** Whether the row last measured can be capitals as well as small letters. */
    private boolean anyCase;

    private float judge(Glyph g, float base, float cap) {
        asked++;
        g.p = net().ask(look(g, base, cap));
        return score(g);
    }
}
