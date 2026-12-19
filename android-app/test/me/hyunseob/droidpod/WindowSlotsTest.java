package me.hyunseob.droidpod;

final class WindowSlotsTest {
    static void run() {
        slots();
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
