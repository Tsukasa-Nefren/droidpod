package me.hyunseob.droidpod;

import java.util.List;

final class PixelSamplerTest {
    static void run() {
        colors();
        grid();
        histogram();
    }

    private static void colors() {
        Check.eq("#FF0000", PixelSampler.hex(0xFFFF0000), "red hex loses alpha");
        Check.eq("#000000", PixelSampler.hex(0xFF000000), "black hex");
        Check.eq("#ABCDEF", PixelSampler.hex(0xFFABCDEF), "lower/upper hex digits");
    }

    private static void grid() {
        int w = 10, h = 10;
        int[] px = new int[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                px[y * w + x] = 0xFF000000 | (y * 16 << 8) | (x * 16);
            }
        }
        PixelSampler.Grid g = PixelSampler.grid(px, w, h, 0, 0, 10, 10, 5, 100);
        Check.eq(2, g.cols, "cols for step 5");
        Check.eq(2, g.rows, "rows for step 5");
        Check.eq(5, g.step, "step kept");
        // samples at cell centers (2,2) and (7,2) ...
        Check.eq(0xFF000000 | (2 * 16 << 8) | (2 * 16), g.colors[0], "first sample center");
        Check.eq(0xFF000000 | (2 * 16 << 8) | (7 * 16), g.colors[1], "second sample center");
        Check.eq(0xFF000000 | (7 * 16 << 8) | (7 * 16), g.colors[3], "last sample center");

        PixelSampler.Grid small = PixelSampler.grid(px, w, h, 0, 0, 10, 10, 1, 9);
        Check.that(small.cols * small.rows <= 9, "max_samples is respected: " + small.cols + "x" + small.rows);
        Check.that(small.step > 1, "step grows to fit max_samples");

        PixelSampler.Grid one = PixelSampler.grid(new int[1000 * 700], 1000, 700, 0, 0, 1000, 700, 0, 1);
        Check.eq(1, one.colors.length, "max_samples 1 is one sample, however large the region");
        PixelSampler.Grid few = PixelSampler.grid(new int[1000 * 700], 1000, 700, 0, 0, 1000, 700, 200, 6);
        Check.that(few.colors.length <= 6, "a step of 200 is raised as well: " + few.cols + "x" + few.rows);

        PixelSampler.Grid clipped = PixelSampler.grid(px, w, h, 8, 8, 100, 100, 1, 100);
        Check.eq(8, clipped.x, "region clipped to bounds x");
        Check.eq(2, clipped.width, "region clipped to bounds width");
        PixelSampler.Grid empty = PixelSampler.grid(px, w, h, 20, 20, 5, 5, 1, 100);
        Check.eq(0, empty.cols, "outside the bitmap is empty");
        Check.eq(0, PixelSampler.sample(px, w, h, -1, 5), "out-of-bounds sample is 0");
    }

    private static void histogram() {
        List<PixelSampler.ColorCount> h = PixelSampler.histogram(new int[] {
                0xFFFF0000, 0xFF00FF00, 0xFFFF0000, 0xFF0000FF, 0xFFFF0000, 0xFF00FF00});
        Check.eq(3, h.size(), "three distinct colors");
        Check.eq("#FF0000", PixelSampler.hex(h.get(0).argb), "most frequent first");
        Check.eq(3, h.get(0).count, "red count");
        Check.eq(2, h.get(1).count, "green count");
        Check.eq(1, h.get(2).count, "blue count");
        Check.eq("#0000FF", PixelSampler.hex(h.get(2).argb), "tie keeps deterministic order");
    }
}
