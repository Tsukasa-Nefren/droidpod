package me.hyunseob.droidpod;

final class OcrEngineTest {
    static void run() {
        templates();
        emptyInput();
        flatImage();
        refusesOversize();
    }

    private static void templates() {
        Check.eq(285, OcrTemplates.COUNT, "bundled templates: 3 fonts x 95 characters");
        Check.eq(12, OcrTemplates.GRID_W, "template grid width");
        Check.eq(16, OcrTemplates.GRID_H, "template grid height");
    }

    private static void emptyInput() {
        OcrEngine.Result r = OcrEngine.recognize(null, 10, 10);
        Check.eq(0, r.lines.size(), "null image has no lines");
        OcrEngine.Result r2 = OcrEngine.recognize(new int[0], 10, 10);
        Check.eq(0, r2.lines.size(), "short array has no lines");
    }

    private static void flatImage() {
        int w = 64, h = 32;
        int[] white = new int[w * h];
        java.util.Arrays.fill(white, 0xFFFFFFFF);
        OcrEngine.Result r = OcrEngine.recognize(white, w, h);
        Check.eq(0, r.lines.size(), "blank image has no text");
        int[] black = new int[w * h];
        java.util.Arrays.fill(black, 0xFF000000);
        OcrEngine.Result r2 = OcrEngine.recognize(black, w, h);
        Check.eq(0, r2.lines.size(), "solid dark image has no text");
    }

    private static void refusesOversize() {
        int w = 2600, h = 1000; // 2.6M pixels, above MAX_PIXELS
        int[] px = new int[w * h];
        OcrEngine.Result r = OcrEngine.recognize(px, w, h);
        Check.eq(0, r.lines.size(), "oversize region is refused, not processed");
    }
}
