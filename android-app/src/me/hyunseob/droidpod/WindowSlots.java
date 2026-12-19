package me.hyunseob.droidpod;

/**
 * Names for the places a window can occupy on the screen, so an agent can
 * target one side of a split screen without knowing Android's window ids.
 * Pure Java so the plain-JVM tests cover the edge cases.
 */
final class WindowSlots {
    static final String FULL = "full";
    static final String LEFT = "left";
    static final String RIGHT = "right";
    static final String TOP = "top";
    static final String BOTTOM = "bottom";
    static final String FLOATING = "floating";
    /** Slots a window reference may name, in documentation order. */
    static final String[] ALL = {FULL, LEFT, RIGHT, TOP, BOTTOM, FLOATING};

    private WindowSlots() {
    }

    static boolean isSlot(String s) {
        if (s == null) return false;
        for (String slot : ALL) if (slot.equals(s)) return true;
        return false;
    }

    /**
     * The slot of a window from its bounds on a screen of sw x sh.
     * A window covering nearly the whole screen is "full"; a tall half is
     * left or right; a wide half is top or bottom; anything smaller (a dialog,
     * a floating window, a picture-in-picture) is "floating".
     */
    static String slot(int left, int top, int right, int bottom, int sw, int sh) {
        if (sw <= 0 || sh <= 0) return FLOATING;
        int l = Math.max(0, Math.min(left, sw));
        int r = Math.max(0, Math.min(right, sw));
        int t = Math.max(0, Math.min(top, sh));
        int b = Math.max(0, Math.min(bottom, sh));
        int w = r - l, h = b - t;
        if (w <= 0 || h <= 0) return FLOATING;
        if (w * 100 >= sw * 88 && h * 100 >= sh * 88) return FULL;
        if (h * 100 >= sh * 70 && w * 100 <= sw * 70) {
            return (l + r) / 2 < sw / 2 ? LEFT : RIGHT;
        }
        if (w * 100 >= sw * 70 && h * 100 <= sh * 70) {
            return (t + b) / 2 < sh / 2 ? TOP : BOTTOM;
        }
        return FLOATING;
    }

    static boolean contains(int left, int top, int right, int bottom, int x, int y) {
        return x >= left && x < right && y >= top && y < bottom;
    }

    /**
     * A thin bar that belongs to a non-app window (a quick-launch bar on the
     * home screen, a floating toolbar): at most 8% of the screen and flat in
     * one dimension. Such a window shows shortcuts, not an app's content, so
     * the guard and the touch-coverage check do not let it block the screen.
     */
    static boolean isAccessoryBar(boolean applicationWindow, boolean systemUi,
            int left, int top, int right, int bottom, int sw, int sh) {
        if (applicationWindow || systemUi) return false;
        if (sw <= 0 || sh <= 0) return false;
        int w = Math.max(0, Math.min(right, sw) - Math.max(0, left));
        int h = Math.max(0, Math.min(bottom, sh) - Math.max(0, top));
        if (w <= 0 || h <= 0) return false;
        long area = (long) w * h;
        long screen = (long) sw * sh;
        if (area * 100 > screen * 8) return false;
        return (long) h * 100 <= (long) sh * 12 || (long) w * 100 <= (long) sw * 12;
    }
}
