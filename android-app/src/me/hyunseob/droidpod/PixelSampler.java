package me.hyunseob.droidpod;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads colors out of a screenshot bitmap without encoding or sending one.
 * Coordinates are pixels of the bitmap (the screen); the caller maps window
 * coordinates to screen pixels first. Pure Java.
 */
final class PixelSampler {
    static final int MAX_POINTS = 64;
    static final int MAX_SAMPLES = 1024;

    static final class Point {
        final int x, y;

        Point(int x, int y) {
            this.x = x;
            this.y = y;
        }
    }

    static final class Grid {
        final int x, y, width, height, step, cols, rows;
        final int[] colors; // row-major ARGB

        Grid(int x, int y, int width, int height, int step, int cols, int rows, int[] colors) {
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
            this.step = step;
            this.cols = cols;
            this.rows = rows;
            this.colors = colors;
        }
    }

    static final class ColorCount {
        final int argb;
        final int count;

        ColorCount(int argb, int count) {
            this.argb = argb;
            this.count = count;
        }
    }

    private PixelSampler() {
    }

    static String hex(int argb) {
        return String.format("#%06X", argb & 0xFFFFFF);
    }

    static int sample(int[] pixels, int width, int height, int x, int y) {
        if (x < 0 || y < 0 || x >= width || y >= height) return 0;
        return pixels[y * width + x];
    }

    /**
     * Samples a grid inside the region. step 0 picks the smallest step that
     * fits maxSamples; an explicit step is raised when it would produce too
     * many samples. Samples sit at the center of each step cell.
     */
    static Grid grid(int[] pixels, int width, int height,
            int x, int y, int rw, int rh, int step, int maxSamples) {
        int l = Math.max(0, Math.min(x, width));
        int t = Math.max(0, Math.min(y, height));
        int r = Math.max(l, Math.min(x + rw, width));
        int b = Math.max(t, Math.min(y + rh, height));
        int w = r - l, h = b - t;
        int cap = Math.max(1, Math.min(maxSamples, MAX_SAMPLES));
        if (w <= 0 || h <= 0) return new Grid(l, t, 0, 0, Math.max(1, step), 0, 0, new int[0]);
        int s = step <= 0 ? 1 : Math.min(200, Math.max(1, step));
        while (true) {
            int cols = (w + s - 1) / s;
            int rows = (h + s - 1) / s;
            if (cols * rows <= cap || s >= 200 || (cols <= 1 && rows <= 1)) {
                int[] out = new int[cols * rows];
                int k = 0;
                for (int row = 0; row < rows; row++) {
                    int py = Math.min(h - 1, row * s + s / 2);
                    for (int col = 0; col < cols; col++) {
                        int px = Math.min(w - 1, col * s + s / 2);
                        out[k++] = pixels[(t + py) * width + (l + px)];
                    }
                }
                return new Grid(l, t, w, h, s, cols, rows, out);
            }
            s++;
        }
    }

    static List<ColorCount> histogram(int[] colors) {
        Map<Integer, Integer> counts = new LinkedHashMap<>();
        for (int c : colors) {
            int rgb = c & 0xFFFFFF;
            Integer n = counts.get(rgb);
            counts.put(rgb, n == null ? 1 : n + 1);
        }
        List<ColorCount> list = new ArrayList<>(counts.size());
        for (Map.Entry<Integer, Integer> e : counts.entrySet()) {
            list.add(new ColorCount(0xFF000000 | e.getKey(), e.getValue()));
        }
        Collections.sort(list, new Comparator<ColorCount>() {
            @Override
            public int compare(ColorCount a, ColorCount b) {
                int byCount = Integer.compare(b.count, a.count);
                return byCount != 0 ? byCount : Integer.compare(a.argb, b.argb);
            }
        });
        return list;
    }
}
