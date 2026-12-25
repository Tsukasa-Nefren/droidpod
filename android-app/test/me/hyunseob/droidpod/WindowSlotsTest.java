package me.hyunseob.droidpod;

final class WindowSlotsTest {
    static void run() {
        slots();
        splits();
        windowsOverASplit();
        besideDividers();
        quarters();
        parts();
        sides();
        panels();
        accessoryBars();
    }

    private static void slots() {
        int w = 1856, h = 2160; // Galaxy Z Fold6 unfolded
        Check.eq("full", WindowSlots.slot(0, 0, w, h, w, h), "a full-screen app window");
        Check.eq("left", WindowSlots.slot(0, 0, 928, h, w, h), "left half of a side-by-side split");
        Check.eq("right", WindowSlots.slot(928, 0, w, h, w, h), "right half of a side-by-side split");
        Check.eq("top", WindowSlots.slot(0, 0, w, 1080, w, h), "top half of a stacked split");
        Check.eq("bottom", WindowSlots.slot(0, 1080, w, h, w, h), "bottom half of a stacked split");
        Check.eq("floating", WindowSlots.slot(200, 300, 900, 900, w, h), "a floating window");
        Check.eq("floating", WindowSlots.slot(0, 0, 0, 0, w, h), "an empty window");
        Check.eq("floating", WindowSlots.slot(0, 0, 800, 800, 0, 0), "no screen size");
        Check.that(WindowSlots.isSlot("left") && !WindowSlots.isSlot("middle") && !WindowSlots.isSlot(null),
                "slot names");
        Check.that(WindowSlots.contains(10, 20, 110, 220, 10, 20), "contains the top-left corner");
        Check.that(!WindowSlots.contains(10, 20, 110, 220, 110, 220), "excludes the bottom-right edge");
    }

    /** Width, height, and what the bars and the camera take at the left, top, right and bottom. */
    private static final int[][] SCREENS = {
            {1856, 2160, 0, 97, 0, 157}, // the inner screen of a Galaxy Z Fold6, with the taskbar
            {2160, 1856, 0, 97, 0, 157}, // turned
            {968, 2376, 0, 110, 0, 126}, // the cover, with navigation buttons
            {2376, 968, 110, 74, 126, 0}, // turned: camera on one side, buttons on the other
    };

    /** Two apps, from 10:90 to 90:10, whether they reach under the bars or leave room for them. */
    private static void splits() {
        for (int[] s : SCREENS) {
            int w = s[0], h = s[1];
            for (int percent : new int[] {10, 25, 30, 40, 50, 60, 70, 75, 80, 87, 90}) {
                for (int bars = 0; bars < 16; bars++) {
                    int l = (bars & 1) == 0 ? 0 : s[2], t = (bars & 2) == 0 ? 0 : s[3];
                    int r = w - ((bars & 4) == 0 ? 0 : s[4]), b = h - ((bars & 8) == 0 ? 0 : s[5]);
                    int x = w * percent / 100, y = h * percent / 100;
                    String at = percent + "% of " + w + "x" + h + " in " + l + "," + t + "," + r + "," + b;
                    // Nine tenths of the screen may count as all of it: the divider tells that side then.
                    boolean first = percent == 90, second = percent == 10;
                    half("left", first, l, t, x - 13, b, w, h, at);
                    half("right", second, x + 13, t, r, b, w, h, at);
                    half("top", first, l, t, r, y - 13, w, h, at);
                    half("bottom", second, l, y + 13, r, b, w, h, at);
                }
            }
            Check.eq("full", WindowSlots.slot(s[2], s[3], w - s[4], h - s[5], w, h), "one app between all the bars of " + w + "x" + h);
        }
    }

    private static void half(String want, boolean orFull, int l, int t, int r, int b, int w, int h, String at) {
        // No app keeps clear of bars on all three sides: some edge of its part is free of them.
        if (r <= l || b <= t || l > 0 && t > 0 && r < w && b < h) return;
        String got = WindowSlots.slot(l, t, r, b, w, h);
        if (!orFull || !"full".equals(got)) Check.eq(want, got, at);
    }

    /** Pop-up windows, dialogs and sheets are no half, however high or wide, until they reach three edges. */
    private static void windowsOverASplit() {
        for (int[] s : SCREENS) {
            int w = s[0], h = s[1];
            for (int pw = 30; pw <= 85; pw += 5) {
                for (int ph = 30; ph <= 97; ph += 5) {
                    int l = w * (99 - pw) / 100, t = h * (99 - ph) / 100;
                    int r = l + w * pw / 100, b = t + h * ph / 100;
                    String size = pw + "% by " + ph + "% of " + w + "x" + h;
                    Check.eq("floating", WindowSlots.slot(l, t, r, b, w, h), "a pop-up window near the corner, " + size);
                    Check.eq("floating", WindowSlots.slot(w / 2 - w * pw / 200, h / 2 - h * ph / 200, w / 2 + w * pw / 200, h / 2 + h * ph / 200, w, h),
                            "in the middle, " + size);
                }
            }
        }
        int w = 1856, h = 2160;
        Check.eq("floating", WindowSlots.slot(1000, 300, 1700, 1900, w, h), "a tall pop-up window over the right half");
        Check.eq("floating", WindowSlots.slot(1150, 140, 1950, 1700, h, w), "a taller one, turned");
        Check.eq("floating", WindowSlots.slot(586, 134, 1574, 1638, h, w), "where Android opens one by itself");
        Check.eq("floating", WindowSlots.slot(180, 500, 1670, 1500, w, h), "a wide one");
        Check.eq("floating", WindowSlots.slot(464, 0, 1392, h, w, h), "an app that keeps the shape of a phone");
        Check.eq("floating", WindowSlots.slot(40, 700, 928, 1500, 968, 2376), "a dialog on the cover");
        Check.eq("floating", WindowSlots.slot(30, 1500, 938, 2340, 968, 2376), "one at its lower edge");
        Check.eq("floating", WindowSlots.slot(20, 1200, 898, 2130, w, h), "one low in the left half");
        Check.eq("bottom", WindowSlots.slot(0, 900, 968, 2376, 968, 2376), "a sheet on the cover");
        Check.eq("bottom", WindowSlots.slot(88, 900, 1768, h, w, h), "one that is not as wide as the screen");
    }

    /** In a split only its own parts have a name, also while the keyboard has moved them up. */
    private static void besideDividers() {
        for (int[] s : SCREENS) {
            int w = s[0], h = s[1];
            for (int percent = 20; percent <= 85; percent += 5) {
                for (int keys : new int[] {0, h * 30 / 100, h * 45 / 100}) {
                    // Android keeps three tenths of the upper app on the screen.
                    int y = h * percent / 100, up = Math.min(keys, (y - 13) * 7 / 10);
                    int[][] across = {{w / 2 - 105, y - 63 - up, w / 2 + 105, y + 63 - up}};
                    String at = percent + "% of " + w + "x" + h + ", moved up by " + up;
                    Check.eq("top", WindowSlots.slot(0, -up, w, y - 13 - up, across, w, h), at);
                    Check.eq("bottom", WindowSlots.slot(0, y + 13 - up, w, h - up, across, w, h), at);
                    Check.eq("floating", WindowSlots.slot(w / 5, y + 60 - up, w * 4 / 5, h - up - 60, across, w, h), "a dialog in the lower one, " + at);
                    // Three apps: the lower half is cut in two.
                    int[][] three = {{0, y - 13 - up, w, y + 13 - up}, {w / 2 - 13, y + 13 - up, w / 2 + 13, h - up}};
                    Check.eq("top", WindowSlots.slot(0, -up, w, y - 13 - up, three, w, h), at);
                    Check.eq("bottom_left", WindowSlots.slot(0, y + 13 - up, w / 2 - 13, h - up, three, w, h), at);
                    Check.eq("bottom_right", WindowSlots.slot(w / 2 + 13, y + 13 - up, w, h - up, three, w, h), at);
                }
            }
        }
        int w = 1856, h = 2160;
        int[][] upright = {{865, 975, 991, 1185}};
        Check.eq("left", WindowSlots.slot(0, 97, 915, 2003, upright, w, h), "the app itself");
        Check.eq("floating", WindowSlots.slot(0, 1200, 915, h, upright, w, h), "a sheet at the lower edge of the left half");
        Check.eq("floating", WindowSlots.slot(941, 0, w, 900, upright, w, h), "a pop-up window pulled into the upper right corner");
        Check.eq("floating", WindowSlots.slot(0, 0, w, 1000, upright, w, h), "one over both apps");
        Check.eq("full", WindowSlots.slot(0, 0, w, h, upright, w, h), "one over all of the split");
        Check.eq("bottom_left", WindowSlots.slot(0, 1200, 915, h, new int[0][], w, h), "without a divider in the list the edges are all there is");
    }

    /** A Fold's three-app split: one half and two quarters, clear of the status bar and the taskbar. */
    private static void quarters() {
        int w = 1856, h = 2160;
        Check.eq("top_left", WindowSlots.slot(0, 0, 923, 1075, w, h), "upper left quarter");
        Check.eq("bottom_left", WindowSlots.slot(0, 1085, 923, h, w, h), "lower left quarter");
        Check.eq("top_right", WindowSlots.slot(933, 90, w, 1030, w, h), "upper right quarter under the status bar");
        Check.eq("bottom_right", WindowSlots.slot(933, 1040, w, 2010, w, h), "lower right quarter above the taskbar");
        Check.eq("right", WindowSlots.slot(933, 0, w, h, w, h), "the half beside two quarters");
        Check.eq("top_left", WindowSlots.slot(0, 0, 700, 860, w, h), "a quarter after the divider moved");
        Check.eq("top_right", WindowSlots.slot(1085, 0, h, 923, h, w), "the same split turned sideways");
        Check.eq("floating", WindowSlots.slot(60, 200, 983, 1275, w, h), "a floating window of that size keeps a margin");
        Check.eq("floating", WindowSlots.slot(0, 540, 923, 1615, w, h), "a window halfway down one side");
        Check.eq("floating", WindowSlots.slot(0, 0, 400, 400, w, h), "a small window in a corner");
        for (String s : WindowSlots.ALL) Check.that(WindowSlots.isSlot(s) && WindowSlots.NAMES.contains(s), s);
    }

    private static String part(String slot, int[]... dividers) {
        return java.util.Arrays.toString(WindowSlots.part(slot, dividers, 1856, 2160));
    }

    /** Which part of a split screen a slot names while no window fills it. */
    private static void parts() {
        int[] upright = {908, 0, 948, 2160}, across = {0, 1060, 1856, 1100};
        Check.eq("null", part("left"), "no divider, no parts");
        Check.eq("[0, 0, 928, 2160]", part("left", upright), "left of the divider");
        Check.eq("[928, 0, 1856, 2160]", part("right", upright), "right of it");
        Check.eq("null", part("top", upright), "side by side has no top");
        Check.eq("null", part("top_right", upright), "nor quarters");
        Check.eq("[0, 0, 1856, 1080]", part("top", across), "above the divider");
        Check.eq("[0, 1080, 1856, 2160]", part("bottom", across), "below it");
        Check.eq("null", part("left", across), "stacked has no left");
        Check.eq("null", part("full", upright), "only halves and quarters are parts");
        Check.eq("null", part("floating", upright), "a floating window has no part");

        int[] rightCut = {948, 1060, 1856, 1100};
        Check.eq("[0, 0, 928, 2160]", part("left", upright, rightCut), "the whole half of a three-app split");
        Check.eq("null", part("right", rightCut, upright), "the other half is two apps");
        Check.eq("[928, 0, 1856, 1080]", part("top_right", upright, rightCut), "its upper quarter");
        Check.eq("[928, 1080, 1856, 2160]", part("bottom_right", upright, rightCut), "its lower quarter");
        Check.eq("null", part("top_left", upright, rightCut), "the whole half has no quarters");
        int[] leftCut = {0, 1060, 908, 1100};
        Check.eq("[0, 0, 928, 1080]", part("top_left", upright, leftCut), "cut on the left");
        Check.eq("[0, 1080, 928, 2160]", part("bottom_left", upright, leftCut), "below that");
        Check.eq("null", part("left", upright, leftCut), "the left half is two apps");
        int[] lowerCut = {908, 1100, 948, 2160};
        Check.eq("[0, 0, 1856, 1080]", part("top", across, lowerCut), "one app above two");
        Check.eq("null", part("bottom", across, lowerCut), "two apps below");
        Check.eq("[0, 1080, 928, 2160]", part("bottom_left", across, lowerCut), "the first of them");
        Check.eq("[928, 1080, 1856, 2160]", part("bottom_right", across, lowerCut), "the second");
        Check.eq("null", part("top_right", across, lowerCut), "none above");

        // Plain Android lists a short handle of each divider, as long across as the other one is up and down.
        int[] handle = {865, 921, 991, 1131}, rightHandle = {1287, 1017, 1497, 1143};
        Check.eq("[0, 0, 928, 2160]", part("left", handle, rightHandle), "the half beside two apps, by handles");
        Check.eq("[928, 1080, 1856, 2160]", part("bottom_right", rightHandle, handle), "the lower of the two");
        Check.eq("null", part("top", handle, rightHandle), "handles side by side make no top");
        int[] flat = {823, 1017, 1033, 1143}, lowerHandle = {865, 1515, 991, 1725};
        Check.eq("[0, 0, 1856, 1080]", part("top", flat, lowerHandle), "the half above two apps, by handles");
        Check.eq("[0, 1080, 928, 2160]", part("bottom_left", lowerHandle, flat), "the first of the two");
        Check.eq("null", part("left", flat, lowerHandle), "handles one above the other make no left");

        int[][] three = {upright, rightCut};
        Check.eq("left", WindowSlots.partAt(400, 900, three, 1856, 2160), "a dialog in the half");
        Check.eq("bottom_right", WindowSlots.partAt(1500, 1500, three, 1856, 2160), "a menu in a quarter");
        Check.eq(null, WindowSlots.partAt(400, 900, new int[0][], 1856, 2160), "no split");
    }

    private static void sides() {
        int[][] beside = {{1670, 0, 1690, 2160}}, below = {{0, 210, 1856, 230}};
        Check.eq("full", WindowSlots.slot(0, 0, 1670, 2160, 1856, 2160), "nine tenths count as the whole screen");
        Check.that(WindowSlots.endsAtDividers(0, 0, 1670, 2160, beside), "but it ends at the divider");
        Check.that(WindowSlots.endsAtDividers(0, 0, 1685, 2160, beside), "also a little under it");
        Check.that(!WindowSlots.endsAtDividers(0, 0, 1856, 2160, beside), "a window over the split does not");
        Check.that(WindowSlots.endsAtDividers(0, 230, 1856, 2160, below), "the lower app");
        Check.that(!WindowSlots.endsAtDividers(0, 0, 1856, 2160, below), "over both");
    }

    private static void panels() {
        Check.eq("inner", FoldDisplay.panel(1856, 2160), "unfolded");
        Check.eq("inner", FoldDisplay.panel(2160, 1856), "unfolded and turned");
        Check.eq("cover", FoldDisplay.panel(968, 2376), "folded");
        Check.eq("cover", FoldDisplay.panel(2376, 968), "folded and turned");
        Check.eq("cover", FoldDisplay.panel(0, 0), "no size yet");
    }

    private static void accessoryBars() {
        int w = 1856, h = 2160;
        Check.that(WindowSlots.isAccessoryBar(false, false, 0, 2040, w, h, w, h),
                "a wallet quick-launch bar at the bottom is an accessory bar");
        Check.that(!WindowSlots.isAccessoryBar(true, false, 0, 2040, w, h, w, h),
                "an app's own window is never an accessory bar");
        Check.that(!WindowSlots.isAccessoryBar(false, true, 0, 0, w, 120, w, h),
                "a system UI window (notification shade, status bar) is never ignored");
        Check.that(!WindowSlots.isAccessoryBar(false, false, 200, 300, 900, 900, w, h),
                "a floating window with content is not an accessory bar");
        Check.that(!WindowSlots.isAccessoryBar(false, false, 0, 1000, w, 1400, w, h),
                "a tall side panel is not an accessory bar");
    }
}
