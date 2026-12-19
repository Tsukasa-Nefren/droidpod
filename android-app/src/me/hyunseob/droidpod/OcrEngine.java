package me.hyunseob.droidpod;

import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * A small, dependency-free OCR for clean on-screen Latin text: digits, ASCII
 * letters and common punctuation. It thresholds a screenshot region with Otsu,
 * splits it into lines and glyphs by connected components, stretches each
 * glyph to a 12x16 grid and looks for the closest of the bundled glyph
 * templates.
 *
 * It runs entirely on the phone: no Play Services, no network, no model file.
 * It does not read Hangul, CJK, cursive or text over busy backgrounds; the
 * result carries a per-line confidence so a caller can tell when to fall back
 * to phone_get_tree or a screenshot.
 *
 * Pure Java (no android.* imports) so the plain-JVM tests cover it directly.
 */
final class OcrEngine {
    static final String ENGINE = "lightweight_latin_v1";
    /** Largest region (in pixels) the engine accepts for one call. */
    static final int MAX_PIXELS = 2_500_000;
    static final int MAX_LINES = 60;
    private static final int MAX_COMPONENTS = 1600;
    private static final float MIN_SCORE = 0.50f;
    private static final float SPACE_FACTOR = 0.22f;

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
    }

    static final class Result {
        final List<Line> lines;
        final float confidence;

        Result(List<Line> lines, float confidence) {
            this.lines = lines;
            this.confidence = confidence;
        }
    }

    private static final class Template {
        final char ch;
        final float aspect;
        final float[] vec;
        final float norm;

        Template(char ch, float aspect, float[] vec) {
            this.ch = ch;
            this.aspect = aspect;
            this.vec = vec;
            double sum = 0;
            for (float v : vec) sum += v * v;
            this.norm = (float) Math.sqrt(sum);
        }
    }

    private static List<Template> templates;

    private static synchronized List<Template> templates() {
        if (templates != null) return templates;
        StringBuilder b64 = new StringBuilder(OcrTemplates.COUNT * 300);
        for (String chunk : OcrTemplates.CHUNKS) b64.append(chunk);
        byte[] raw = Base64.getDecoder().decode(b64.toString());
        int gw = OcrTemplates.GRID_W, gh = OcrTemplates.GRID_H;
        int cell = gw * gh;
        int size = 4 + cell;
        int count = Math.min(OcrTemplates.COUNT, raw.length / size);
        List<Template> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int off = i * size;
            int code = ((raw[off] & 0xFF) << 8) | (raw[off + 1] & 0xFF);
            int aspect = ((raw[off + 2] & 0xFF) << 8) | (raw[off + 3] & 0xFF);
            float[] vec = new float[cell];
            for (int k = 0; k < cell; k++) vec[k] = (raw[off + 4 + k] & 0xFF) / 100f;
            list.add(new Template((char) code, Math.max(0.1f, aspect / 100f), vec));
        }
        templates = Collections.unmodifiableList(list);
        return templates;
    }

    private static final class Comp {
        int l, t, r, b, count;

        int w() {
            return r - l + 1;
        }

        int h() {
            return b - t + 1;
        }

        int centerY() {
            return (t + b) / 2;
        }
    }

    private static final class LineGroup {
        int top = Integer.MAX_VALUE, bottom = -1;
        long sumH;
        int n;
        final List<Comp> comps = new ArrayList<>();

        float avgH() {
            return n == 0 ? 1f : (float) sumH / n;
        }

        int centerY() {
            return (top + bottom) / 2;
        }
    }

    private static final class Glyph {
        final int l, t, r, b;
        char ch = '?';
        float score;

        Glyph(int l, int t, int r, int b) {
            this.l = l;
            this.t = t;
            this.r = r;
            this.b = b;
        }

        int w() {
            return r - l + 1;
        }

        int h() {
            return b - t + 1;
        }
    }

    private OcrEngine() {
    }

    static Result recognize(int[] argb, int width, int height) {
        if (argb == null || width <= 0 || height <= 0 || argb.length < width * height
                || (long) width * height > MAX_PIXELS) {
            return new Result(Collections.<Line>emptyList(), 0f);
        }
        int n = width * height;
        int[] lum = new int[n];
        int[] hist = new int[256];
        long sumAll = 0;
        for (int i = 0; i < n; i++) {
            int c = argb[i];
            int l = (((c >> 16) & 0xFF) * 299 + ((c >> 8) & 0xFF) * 587 + (c & 0xFF) * 114 + 500) / 1000;
            lum[i] = l;
            hist[l]++;
            sumAll += l;
        }
        int threshold = otsu(hist, n, sumAll);
        long below = 0;
        for (int i = 0; i <= threshold; i++) below += hist[i];
        boolean darkInk = below <= n - below;
        byte[] ink = new byte[n];
        int inkCount = 0;
        for (int i = 0; i < n; i++) {
            boolean on = darkInk ? lum[i] <= threshold : lum[i] > threshold;
            if (on) {
                ink[i] = 1;
                inkCount++;
            }
        }
        if (inkCount == 0) return new Result(Collections.<Line>emptyList(), 0f);

        List<Comp> comps = components(ink, width, height);
        if (comps.isEmpty()) return new Result(Collections.<Line>emptyList(), 0f);
        if (comps.size() > MAX_COMPONENTS) {
            Collections.sort(comps, (a, b) -> Integer.compare(b.count, a.count));
            comps = new ArrayList<>(comps.subList(0, MAX_COMPONENTS));
        }

        List<LineGroup> groups = groupLines(comps);
        Collections.sort(groups, Comparator.comparingInt(g -> g.top));
        List<Template> tmpls = templates();
        List<Line> lines = new ArrayList<>();
        float confSum = 0;
        int charSum = 0;
        for (LineGroup g : groups) {
            if (lines.size() >= MAX_LINES) break;
            List<Glyph> glyphs = glyphsOf(g, ink, width);
            if (glyphs.isEmpty()) continue;
            StringBuilder sb = new StringBuilder();
            int lineL = Integer.MAX_VALUE, lineT = Integer.MAX_VALUE, lineR = -1, lineB = -1;
            float lineScore = 0;
            int counted = 0;
            int prevR = -1;
            int medianH = medianHeight(glyphs);
            for (Glyph gl : glyphs) {
                match(gl, ink, width, tmpls);
                if (prevR >= 0) {
                    int gap = gl.l - prevR - 1;
                    if (gap > Math.max(2, Math.round(medianH * SPACE_FACTOR))) sb.append(' ');
                }
                if (sb.length() > 0 && sb.charAt(sb.length() - 1) != ' ' && !sb.toString().trim().isEmpty()) {
                    // A glyph that failed to score well is kept as '?' only when it still
                    // looks like a character; tiny noise is skipped below.
                }
                sb.append(gl.ch);
                prevR = Math.max(prevR, gl.r);
                lineL = Math.min(lineL, gl.l);
                lineT = Math.min(lineT, gl.t);
                lineR = Math.max(lineR, gl.r);
                lineB = Math.max(lineB, gl.b);
                lineScore += gl.score;
                counted++;
            }
            String text = sb.toString().trim().replaceAll("\\s+", " ");
            if (text.isEmpty() || counted == 0) continue;
            float conf = counted == 0 ? 0 : Math.max(0f, Math.min(1f, lineScore / counted));
            lines.add(new Line(text, lineL, lineT, lineR + 1, lineB + 1, conf));
            confSum += conf * counted;
            charSum += counted;
        }
        return new Result(lines, charSum == 0 ? 0f : confSum / charSum);
    }

    private static int otsu(int[] hist, int total, long sumAll) {
        long wB = 0, sumB = 0;
        double best = -1;
        int bestT = 127;
        for (int t = 0; t < 256; t++) {
            wB += hist[t];
            if (wB == 0) continue;
            long wF = total - wB;
            if (wF == 0) break;
            sumB += (long) t * hist[t];
            double mB = (double) sumB / wB;
            double mF = (double) (sumAll - sumB) / wF;
            double v = (double) wB * wF * (mB - mF) * (mB - mF);
            if (v > best) {
                best = v;
                bestT = t;
            }
        }
        return bestT;
    }

    /** 8-connected components of ink pixels, tiny specks dropped. */
    private static List<Comp> components(byte[] ink, int width, int height) {
        int n = width * height;
        boolean[] seen = new boolean[n];
        int[] stack = new int[Math.min(n, 1 << 16)];
        List<Comp> out = new ArrayList<>();
        for (int start = 0; start < n; start++) {
            if (ink[start] == 0 || seen[start]) continue;
            Comp c = new Comp();
            c.l = width;
            c.t = height;
            c.r = -1;
            c.b = -1;
            int sp = 0;
            stack[sp++] = start;
            seen[start] = true;
            while (sp > 0) {
                int p = stack[--sp];
                int x = p % width, y = p / width;
                c.count++;
                if (x < c.l) c.l = x;
                if (x > c.r) c.r = x;
                if (y < c.t) c.t = y;
                if (y > c.b) c.b = y;
                for (int dy = -1; dy <= 1; dy++) {
                    int ny = y + dy;
                    if (ny < 0 || ny >= height) continue;
                    for (int dx = -1; dx <= 1; dx++) {
                        if (dx == 0 && dy == 0) continue;
                        int nx = x + dx;
                        if (nx < 0 || nx >= width) continue;
                        int q = ny * width + nx;
                        if (ink[q] == 0 || seen[q]) continue;
                        seen[q] = true;
                        if (sp == stack.length) {
                            int[] bigger = new int[Math.min(n, stack.length * 2)];
                            System.arraycopy(stack, 0, bigger, 0, sp);
                            stack = bigger;
                        }
                        stack[sp++] = q;
                    }
                }
            }
            if (c.count >= 2 && c.w() >= 1 && c.h() >= 1) out.add(c);
        }
        return out;
    }

    private static List<LineGroup> groupLines(List<Comp> comps) {
        Collections.sort(comps, (a, b) -> Integer.compare(a.centerY(), b.centerY()));
        List<LineGroup> groups = new ArrayList<>();
        for (Comp c : comps) {
            float ch = c.h();
            LineGroup best = null;
            float bestRatio = 0;
            for (LineGroup g : groups) {
                float avgH = g.avgH();
                int overlap = Math.min(c.b, g.bottom) - Math.max(c.t, g.top) + 1;
                if (overlap <= 0) continue;
                float ratio = overlap / Math.min(ch, avgH);
                int cy = c.centerY();
                if (ratio >= 0.55f && cy >= g.top - avgH * 0.8f && cy <= g.bottom + avgH * 0.8f) {
                    if (ratio > bestRatio) {
                        bestRatio = ratio;
                        best = g;
                    }
                }
            }
            if (best == null) {
                best = new LineGroup();
                groups.add(best);
            }
            best.top = Math.min(best.top, c.t);
            best.bottom = Math.max(best.bottom, c.b);
            best.sumH += c.h();
            best.n++;
            best.comps.add(c);
        }
        return groups;
    }

    private static List<Glyph> glyphsOf(LineGroup group, byte[] ink, int width) {
        List<Comp> list = new ArrayList<>(group.comps);
        Collections.sort(list, (a, b) -> Integer.compare(a.l, b.l));
        boolean changed = true;
        int guard = 0;
        while (changed && list.size() > 1 && guard++ < 200) {
            changed = false;
            outer:
            for (int i = 0; i < list.size(); i++) {
                Comp a = list.get(i);
                for (int j = i + 1; j < list.size(); j++) {
                    Comp b = list.get(j);
                    if (mergeable(a, b)) {
                        a.l = Math.min(a.l, b.l);
                        a.t = Math.min(a.t, b.t);
                        a.r = Math.max(a.r, b.r);
                        a.b = Math.max(a.b, b.b);
                        a.count += b.count;
                        list.remove(j);
                        changed = true;
                        break outer;
                    }
                }
            }
        }
        Collections.sort(list, (a, b) -> Integer.compare(a.l, b.l));
        int lineH = Math.max(1, group.bottom - group.top + 1);
        List<Glyph> out = new ArrayList<>(list.size());
        for (Comp c : list) {
            // Specks much smaller than the line are noise, not punctuation.
            if (c.w() > lineH * 4 || c.h() > lineH * 2) continue;
            if (c.w() <= 1 && c.h() <= 1) continue;
            if (c.count < Math.max(2, lineH / 14)) continue;
            out.add(new Glyph(c.l, c.t, c.r, c.b));
        }
        return out;
    }

    /** Pieces of one glyph: stacked marks (i, j, :, =) or a mark sitting over another part. */
    private static boolean mergeable(Comp a, Comp b) {
        int ov = Math.min(a.r, b.r) - Math.max(a.l, b.l) + 1;
        int minW = Math.min(a.w(), b.w());
        if (ov > 0 && ov * 100 >= minW * 45) return true;
        int vgap = Math.max(a.t, b.t) - Math.min(a.b, b.b) - 1;
        if (vgap < 0) vgap = 0;
        int maxH = Math.max(a.h(), b.h());
        int bigArea = Math.max(a.count, b.count);
        int smallArea = Math.min(a.count, b.count);
        int innerL = Math.max(a.l, b.l), innerR = Math.min(a.r, b.r);
        boolean within = innerL <= innerR + 1;
        return within && smallArea * 100 <= bigArea * 40 && vgap * 100 <= maxH * 45;
    }

    private static int medianHeight(List<Glyph> glyphs) {
        int[] hs = new int[glyphs.size()];
        for (int i = 0; i < hs.length; i++) hs[i] = glyphs.get(i).h();
        java.util.Arrays.sort(hs);
        return Math.max(1, hs[hs.length / 2]);
    }

    private static void match(Glyph gl, byte[] ink, int width, List<Template> tmpls) {
        int gw = OcrTemplates.GRID_W, gh = OcrTemplates.GRID_H;
        int w = gl.w(), h = gl.h();
        float[] sums = new float[gw * gh];
        int[] counts = new int[gw * gh];
        for (int y = 0; y < h; y++) {
            int ty = Math.min(gh - 1, y * gh / h);
            int row = (gl.t + y) * width + gl.l;
            for (int x = 0; x < w; x++) {
                int tx = Math.min(gw - 1, x * gw / w);
                int idx = ty * gw + tx;
                counts[idx]++;
                if (ink[row + x] != 0) sums[idx] += 1f;
            }
        }
        float[] vec = new float[gw * gh];
        double norm2 = 0;
        for (int i = 0; i < vec.length; i++) {
            vec[i] = counts[i] == 0 ? 0f : sums[i] / counts[i];
            norm2 += vec[i] * vec[i];
        }
        float norm = (float) Math.sqrt(norm2);
        if (norm < 1e-4f) {
            gl.ch = ' ';
            gl.score = 0f;
            return;
        }
        float aspect = (float) w / h;
        float best = -1f;
        char bestCh = '?';
        for (Template t : tmpls) {
            if (t.norm < 1e-4f) continue;
            double dot = 0;
            for (int i = 0; i < vec.length; i++) dot += vec[i] * t.vec[i];
            float cos = (float) (dot / (norm * t.norm));
            float ratio = aspect / t.aspect;
            float logRatio = Math.abs((float) Math.log(ratio));
            float penalty = 0.28f * Math.min(1f, logRatio);
            float score = cos - penalty;
            if (score > best) {
                best = score;
                bestCh = t.ch;
            }
        }
        gl.ch = best >= MIN_SCORE ? bestCh : '?';
        gl.score = Math.max(0f, Math.min(1f, (best - MIN_SCORE * 0.5f) / (1f - MIN_SCORE * 0.5f)));
    }
}
