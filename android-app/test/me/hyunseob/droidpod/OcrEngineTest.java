package me.hyunseob.droidpod;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;

final class OcrEngineTest {
    static void run() {
        weights();
        emptyInput();
        flatImage();
        refusesOversize();
        wholeInnerDisplay();
        smallPrintAboveATitle();
        saysWhenItLeftSomethingOut();
        aFrameIsNoCharacter();
        linesOfATableAreNoCharacters();
        aZeroWithASpeckStays();
        underlinedTextIsStillRead();
        realScreens();
        buttonsInARowHaveTheirOwnPlaces();
        lookAlikesFollowTheirNeighbours();
        roundLettersOfAHeavyTitleStay();
        aTileTakesNoShortWord();
        theLineUnderALinkIsNoUnderscore();
        widelySetLettersAreOneWord();
        aCodeIsPartlyGuessed();
        aGuessLowersTheConfidence();
        unknownLettersAreNoWords();
    }

    private static void weights() {
        int[] layers = OcrTemplates.LAYERS;
        int want = 0, have = 0;
        for (int k = 0; k + 1 < layers.length; k++) want += (layers[k] + 1) * layers[k + 1];
        for (String chunk : OcrTemplates.CHUNKS) have += chunk.replace("=", "").length() * 6 / 8;
        Check.that(Math.abs(want - have) <= OcrTemplates.CHUNKS.length, "one byte for every weight: " + want + ", " + have);
        Check.eq(OcrTemplates.GRID_W * OcrTemplates.GRID_H + 4, layers[0], "the net sees the grid and the place on the line");
        Check.eq(OcrTemplates.CHARS.length() + 1, layers[layers.length - 1], "one answer for every character, one for none");
        Check.eq(OcrTemplates.CHARS.length() * 4, OcrTemplates.EDGES.length(), "the place of every character");
    }

    /** A grey picture from android-app/test/ocr, cut out of a screenshot. */
    private static BufferedImage picture(String name) {
        try {
            return ImageIO.read(new File(System.getProperty("droidpod.res.dir"), "../test/ocr/" + name + ".png"));
        } catch (IOException e) {
            throw new IllegalStateException(name, e);
        }
    }

    private static OcrEngine.Result readPicture(String name) {
        BufferedImage im = picture(name);
        int w = im.getWidth(), h = im.getHeight();
        return OcrEngine.recognize(im.getRGB(0, 0, w, h, null, 0, w), w, h);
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
        int w = 2161, h = 1856; // one column more than the inner display, above MAX_PIXELS
        int[] px = new int[w * h];
        OcrEngine.Result r = OcrEngine.recognize(px, w, h);
        Check.eq(0, r.lines.size(), "oversize region is refused, not processed");
    }

    private static final String LETTERS = "HKMBRFLOTidhjrbftoelnaI104752";
    private static BufferedImage letters;

    /** Draws one letter of Roboto with capitals h pixels high, the top of the capitals at y; returns its width. */
    private static int draw(int[] px, int width, char ch, int x, int y, int h) {
        if (letters == null) letters = picture("letters");
        int at = LETTERS.indexOf(ch) * 64, l = 64, r = 0;
        if (at < 0) throw new IllegalArgumentException("no letter " + ch);
        for (int gy = 0; gy < 72; gy++) {
            for (int gx = 0; gx < 64; gx++) {
                if ((letters.getRGB(at + gx, gy) & 0xFF) > 200) continue;
                l = Math.min(l, gx);
                r = Math.max(r, gx + 1);
            }
        }
        // in the picture the capitals are 48 pixels high and begin in row 8
        int w = Math.max(1, Math.round((r - l) * h / 48f)), step = 6;
        for (int gy = -h / 6; gy < h * 4 / 3; gy++) {
            for (int gx = 0; gx < w; gx++) {
                int sum = 0;
                for (int k = 0; k < step * step; k++) {
                    int sx = (int) ((gx + (k % step + 0.5) / step) * 48 / h), sy = 8 + (int) Math.floor((gy + (k / step + 0.5) / step) * 48 / h);
                    sum += sy < 0 || sy > 71 || l + sx >= r ? 255 : letters.getRGB(at + l + sx, sy) & 0xFF;
                }
                int v = sum / (step * step);
                if (v < 250 && y + gy >= 0) px[(y + gy) * width + x + gx] = 0xFF000000 | v * 0x10101;
            }
        }
        return w;
    }

    private static int[] page(int w, int h) {
        int[] px = new int[w * h];
        java.util.Arrays.fill(px, 0xFFFFFFFF);
        return px;
    }

    /** An unfolded Fold6 full of text holds more letters than the engine once kept; the thin ones went missing. */
    private static void wholeInnerDisplay() {
        int w = 1856, h = 2160;
        int[] px = page(w, h);
        String letters = "Hid4tKFjB7irLfR";
        List<String> want = new ArrayList<>();
        int k = 0, count = 0;
        for (int y = 20; y + 32 < h; y += 40) {
            StringBuilder line = new StringBuilder();
            for (int x = 20; x < w - 40; count++) {
                char c = letters.charAt(k++ % letters.length());
                x += draw(px, w, c, x, y, 24) + 4;
                line.append(c);
            }
            want.add(line.toString());
        }
        Check.that(count > 4000, "the page is full: " + count + " letters");
        OcrEngine.Result r = OcrEngine.recognize(px, w, h);
        Check.eq(want.size(), r.lines.size(), "every line once, no line of dots");
        int read = 0, right = 0;
        for (int i = 0; i < Math.min(want.size(), r.lines.size()); i++) {
            String got = r.lines.get(i).text.replace(" ", "");
            read += got.length();
            for (int j = 0; j < Math.min(got.length(), want.get(i).length()); j++) {
                if (got.charAt(j) == want.get(i).charAt(j)) right++;
            }
        }
        Check.eq(count, read, "no letter is dropped");
        Check.that(right * 10 >= count * 8, "and they are read right: " + right + " of " + count);
        Check.that(!r.truncated, "nothing was left out");
    }

    private static void smallPrintAboveATitle() {
        int[] px = page(600, 120);
        int x = 20;
        for (char c : "KBRHFLKBRH".toCharArray()) x += draw(px, 600, c, x, 20, 14) + 4;
        x = 20;
        for (char c : "HKMBR".toCharArray()) x += draw(px, 600, c, x, 42, 48) + 8;
        OcrEngine.Result r = OcrEngine.recognize(px, 600, 120);
        Check.eq(2, r.lines.size(), "small print stays a line of its own");
        Check.eq("HKMBR", r.lines.get(1).text.replace(" ", ""), "and the title keeps its letters");
    }

    private static void saysWhenItLeftSomethingOut() {
        int w = 1200, h = 1200;
        int[] px = page(w, h);
        for (int y = 2; y < h - 4; y += 10) {
            for (int x = 2; x < w - 4; x += 10) px[y * w + x] = px[y * w + x + 1] = px[(y + 1) * w + x] = 0xFF000000;
        }
        Check.that(OcrEngine.recognize(px, w, h).truncated, "14400 specks are more than it reads at once");
    }

    private static void box(int[] px, int width, int l, int t, int r, int b, int thick) {
        for (int y = t; y < b; y++) {
            for (int x = l; x < r; x++) {
                if (x < l + thick || x >= r - thick || y < t + thick || y >= b - thick) px[y * width + x] = 0xFF000000;
            }
        }
    }

    private static int word(int[] px, int width, String word, int x, int y, int h) {
        for (char c : word.toCharArray()) x += draw(px, width, c, x, y, h) + 4;
        return x;
    }

    private static String read(int[] px, int width) {
        return OcrEngine.recognize(px, width, px.length / width).text.replace(" ", "").replace('\n', '|');
    }

    /** The label of a pin on a map or a button with an outline: the outline used to be read, as one '?'. */
    private static void aFrameIsNoCharacter() {
        int[] px = page(300, 100);
        int right = word(px, 300, "HKMBR", 30, 34, 30);
        box(px, 300, 16, 20, right + 10, 78, 2);
        Check.eq("HKMBR", read(px, 300), "a word in a frame");
        box(px, 300, 8, 12, right + 18, 86, 2);
        Check.eq("HKMBR", read(px, 300), "and in two of them");
    }

    private static void linesOfATableAreNoCharacters() {
        int[] px = page(420, 160);
        String[][] cells = {{"HKM", "BRF"}, {"RHB", "MKH"}};
        for (int row = 0; row < 2; row++) {
            for (int col = 0; col < 2; col++) {
                box(px, 420, 10 + col * 200, 10 + row * 70, 212 + col * 200, 82 + row * 70, 2);
                word(px, 420, cells[row][col], 40 + col * 200, 30 + row * 70, 30);
            }
        }
        Check.eq("HKMBRF|RHBMKH", read(px, 420), "the cells of a table");
    }

    private static void aZeroWithASpeckStays() {
        int[] px = page(120, 100);
        for (int y = 0; y < 60; y++) {
            for (int x = 0; x < 40; x++) {
                double in = Math.pow((x - 19.5) / 18, 2) + Math.pow((y - 29.5) / 28, 2);
                double out = Math.pow((x - 19.5) / 20, 2) + Math.pow((y - 29.5) / 30, 2);
                if (out <= 1 && in > 1) px[(20 + y) * 120 + 30 + x] = 0xFF000000;
            }
        }
        px[50 * 120 + 50] = px[50 * 120 + 51] = 0xFF000000;
        List<OcrEngine.Line> lines = OcrEngine.recognize(px, 120, 100).lines;
        Check.that(!lines.isEmpty() && lines.get(0).right - lines.get(0).left == 40, "a thin 0 with a speck inside is kept");
    }

    private static void underlinedTextIsStillRead() {
        int[] px = page(300, 80);
        int right = word(px, 300, "HKMBR", 20, 20, 30);
        for (int x = 20; x < right; x++) px[55 * 300 + x] = px[56 * 300 + x] = 0xFF000000;
        Check.that(read(px, 300).startsWith("HKMBR"), "an underlined word: " + read(px, 300));
    }

    private static void realScreens() {
        String[][] want = {
                {"plan", "Living room\n27.9 m²\nBedroom\n21.9 m²\nKitchen 2.02"},
                {"article", "\"I'll walk,\" said Iris Miller, who lives in Mill Lane;"},
                {"table", "4 x 1 L $27.90 16/01/2027\n25 m £1,240.00 Sat, 16 Jan 2027"},
                {"buttons", "Continue Install Delete all Pay later\nNot available OK Book a viewing"},
                {"gradient", "Income $4,310.00 and expenses $2,781.40\nCompared with the previous month"},
                {"accents", "Schließen · Zurück · Menü · Übersicht · Größe ändern"},
                {"french", "Vérifiez l'état de la batterie à côté"},
                {"mono", "21.5 °C\n6.5 m²"},
                {"link", "Learn more about app languages"},
                {"percent", "100% off, 5%"},
        };
        for (String[] w : want) Check.eq(w[1], readPicture(w[0]).text, "the picture " + w[0]);
    }

    /** A client taps the middle of what it looked for: that must not be the gap between two buttons. */
    private static void buttonsInARowHaveTheirOwnPlaces() {
        for (OcrEngine.Line l : readPicture("buttons").lines) {
            if (l.text.equals("Install")) {
                Check.that(l.left > 290 && l.right < 405 && l.top > 15 && l.bottom < 70, "the place of Install: " + l.left + "," + l.top + "," + l.right + "," + l.bottom);
                return;
            }
        }
        Check.that(false, "Install is a line of its own");
    }

    private static void lookAlikesFollowTheirNeighbours() {
        for (String word : new String[] {"Lionel", "bill", "Hotel", "Illinoi", "roll", "14", "2041", "107"}) {
            int[] px = page(400, 90);
            word(px, 400, word, 30, 24, 30);
            Check.eq(word, read(px, 400), "l and I among letters, 1 and 0 among digits");
        }
    }

    /** In a bold title the strokes are as wide as a button's edge, and an o looks like a disc with a character on it. */
    private static void roundLettersOfAHeavyTitleStay() {
        int[] px = page(420, 130);
        int x = 30 + draw(px, 420, 'H', 30, 40, 50) + 8;
        for (int i = 0; i < 2; i++, x += 56) {
            for (int dy = 0; dy < 50; dy++) {
                for (int dx = 0; dx < 48; dx++) {
                    double out = Math.pow((dx - 23.5) / 24, 2) + Math.pow((dy - 24.5) / 25, 2), in = Math.pow((dx - 23.5) / 9, 2) + Math.pow((dy - 24.5) / 12, 2);
                    if (out <= 1 && in > 1) px[(40 + dy) * 420 + x + dx] = 0xFF000000;
                }
            }
        }
        draw(px, 420, 'K', x, 40, 50);
        Check.eq("HOOK", read(px, 420).toUpperCase(), "no letter of a bold title is lost");
    }

    private static void aTileTakesNoShortWord() {
        for (String word : new String[] {"5", "51", "HK", "7"}) {
            for (int y : new int[] {24, 58}) {
                int[] px = page(300, 140);
                for (int k = 0; k < 104 * 104; k++) px[(18 + k / 104) * 300 + 20 + k % 104] = 0xFF1A73E8;
                word(px, 300, word, 142, y, 26);
                Check.eq(word, read(px, 300), "a word beside a coloured tile");
            }
        }
    }

    private static void theLineUnderALinkIsNoUnderscore() {
        int[] px = page(420, 90);
        int gap = word(px, 420, "HKM", 20, 20, 30), right = word(px, 420, "BRF", gap + 14, 20, 30);
        for (int x = 20; x < right; x++) {
            // it leaves room for the tails of the letters on both sides of the space
            if (x >= gap - 14 && x < gap - 4 || x >= gap + 12 && x < gap + 22) continue;
            px[56 * 420 + x] = px[57 * 420 + x] = 0xFF000000;
        }
        Check.eq("HKM BRF", OcrEngine.recognize(px, 420, 90).text, "a link of two words");
    }

    private static void widelySetLettersAreOneWord() {
        int[] px = page(560, 80);
        int x = 20;
        for (char c : "HKMBRFTHKM".toCharArray()) x += draw(px, 560, c, x, 25, 26) + 16;
        Check.eq("HKMBRFTHKM", OcrEngine.recognize(px, 560, 80).text, "letters half a capital apart");
    }

    /** In a word the neighbours decide, in a code nothing does. */
    private static void aCodeIsPartlyGuessed() {
        for (String code : new String[] {"K0Il1", "4lI0", "BI", "II"}) {
            int[] px = page(300, 80);
            word(px, 300, code, 20, 20, 30);
            OcrEngine.Result r = OcrEngine.recognize(px, 300, 80);
            Check.that(r.confidence < 0.9f, "a code with look-alikes: " + r.text + " " + r.confidence);
        }
        for (String word : new String[] {"Hotel", "bill", "1042", "It"}) {
            int[] px = page(300, 80);
            word(px, 300, word, 20, 20, 30);
            OcrEngine.Result r = OcrEngine.recognize(px, 300, 80);
            Check.that(r.confidence >= 0.9f, "a word with them: " + r.text + " " + r.confidence);
        }
    }

    private static void aGuessLowersTheConfidence() {
        int[] px = page(300, 80);
        word(px, 300, "HKMBR", 20, 20, 30);
        float clear = OcrEngine.recognize(px, 300, 80).confidence;
        Check.that(clear > 0.9f, "clear letters: " + clear);
        // one letter is printed over another
        for (String two : new String[] {"BT", "KO", "Ma", "4a"}) {
            px = page(300, 80);
            int x = word(px, 300, "HK", 20, 20, 30);
            for (char c : two.toCharArray()) draw(px, 300, c, x, 20, 30);
            word(px, 300, "BR", x + 30, 20, 30);
            OcrEngine.Result r = OcrEngine.recognize(px, 300, 80);
            Check.that(r.confidence < 0.6f, "a letter that is a guess makes the word one: " + r.text + " " + r.confidence);
        }
    }

    /** Hangul and other letters the engine does not know must not come back as words it is sure of. */
    private static void unknownLettersAreNoWords() {
        OcrEngine.Result r = readPicture("hangul");
        Check.that(r.confidence < 0.6f && r.text.indexOf('?') >= 0, "not letters it knows: " + r.text + " " + r.confidence);
        for (OcrEngine.Line l : r.lines) Check.that(l.confidence < 0.8f, "nor a line of them: " + l.text + " " + l.confidence);
    }
}
