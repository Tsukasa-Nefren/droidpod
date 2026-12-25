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
    static final String TOP_LEFT = "top_left";
    static final String TOP_RIGHT = "top_right";
    static final String BOTTOM_LEFT = "bottom_left";
    static final String BOTTOM_RIGHT = "bottom_right";
    static final String FLOATING = "floating";
    /** Slots a window reference may name, in documentation order. */
    static final String[] ALL = {FULL, LEFT, RIGHT, TOP, BOTTOM,
            TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT, FLOATING};
    /** The same as one phrase, for error messages. */
    static final String NAMES = String.join(", ", ALL);

    private WindowSlots() {
    }

    static boolean isSlot(String s) {
        if (s == null) return false;
        for (String slot : ALL) if (slot.equals(s)) return true;
        return false;
    }

    /**
     * The slot of a window from its bounds on a screen of sw x sh. The edges it
     * reaches tell, not its size: a split divides the screen anywhere from 10
     * to 90 to 90 to 10, and a pop-up window can be as high as the screen. One
     * that covers nearly all of it, or reaches all four edges, is "full"; three
     * edges make a half; about a quarter of the screen in a corner is that
     * corner (a Fold's three-app split is one half and two quarters); anything
     * else (a dialog, a floating window, a picture-in-picture) is "floating".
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
        // A bar or the camera may lie between a window and an edge it reaches, but not on every side of it.
        if (l == 0 || r == sw || t == 0 || b == sh) {
            boolean onLeft = l * 10 <= sw, onRight = r * 10 >= sw * 9, onTop = t * 10 <= sh, onBottom = b * 10 >= sh * 9;
            if (onTop && onBottom && onLeft && onRight) return FULL;
            if (onTop && onBottom && onLeft != onRight) return onLeft ? LEFT : RIGHT;
            if (onLeft && onRight && onTop != onBottom) return onTop ? TOP : BOTTOM;
        }
        return corner(l, t, r, b, sw, sh);
    }

    /**
     * The same for a window on a screen with these dividers (see {@link #part}): one of the parts they make,
     * "full" or "floating". The keyboard moves two apps, one above the other, up together with their divider.
     * The lower one ends far above the lower edge then, and can come as close to the upper edge as a bar.
     */
    static String slot(int left, int top, int right, int bottom, int[][] dividers, int sw, int sh) {
        String slot = slot(left, top, right, bottom, sw, sh);
        if (dividers.length == 0 || FULL.equals(slot)) return slot;
        String at = partAt((Math.max(left, 0) + Math.min(right, sw)) / 2, (Math.max(top, 0) + Math.min(bottom, sh)) / 2, dividers, sw, sh);
        if (at == null || at.equals(slot)) return slot;
        int[] p = part(at, dividers, sw, sh);
        int near = Math.max(sw, sh) / 50;
        boolean moved = p[1] > 0 && Math.abs(top - p[1]) <= near && Math.abs(left - p[0]) <= near && Math.abs(right - p[2]) <= near;
        return moved ? at : FLOATING;
    }

    /**
     * A split-screen quarter touches one side of the screen, and the top or
     * bottom except for the system bars. A floating window keeps a margin. The
     * smallest one is three tenths each way, less the divider and a bar.
     */
    private static String corner(int l, int t, int r, int b, int sw, int sh) {
        int w = r - l, h = b - t;
        if (w * 100 < sw * 25 || w * 100 > sw * 70 || h * 100 < sh * 20 || h * 100 > sh * 70) return FLOATING;
        boolean onLeft = l * 100 <= sw, onRight = r * 100 >= sw * 99;
        boolean onTop = t * 100 <= sh * 8, onBottom = b * 100 >= sh * 90;
        if (onLeft == onRight || onTop == onBottom) return FLOATING;
        if (onTop) return onLeft ? TOP_LEFT : TOP_RIGHT;
        return onLeft ? BOTTOM_LEFT : BOTTOM_RIGHT;
    }

    /**
     * The part of a split screen that a half or quarter slot names, as {left,
     * top, right, bottom}, or null when the screen is not split that way. The
     * long divider makes the halves; a short one, in a three-app split, cuts
     * one of them into quarters. Each divider is {left, top, right, bottom}.
     */
    static int[] part(String slot, int[][] dividers, int sw, int sh) {
        int[] v = null, h = null;
        for (int[] d : dividers) {
            if (d[3] - d[1] > d[2] - d[0]) v = d;
            else h = d;
        }
        if (v == null && h == null) return null;
        int x = v == null ? 0 : (v[0] + v[2]) / 2;
        int y = h == null ? 0 : (h[1] + h[3]) / 2;
        boolean sideBySide = h == null || v != null
                && (long) (v[3] - v[1]) * sw >= (long) (h[2] - h[0]) * sh;
        if (v != null && h != null) {
            // Android may list only a short handle of each. That of the halves lies on the middle of the
            // screen, the other one on the middle of the half it cuts.
            long offV = (long) Math.abs(v[1] + v[3] - sh) * sw, offH = (long) Math.abs(h[0] + h[2] - sw) * sh;
            if (offV != offH) sideBySide = offV < offH;
        }
        boolean cut = v != null && h != null;
        // Which half is cut: the second one (right or bottom), else the first.
        boolean second = cut && (sideBySide ? (h[0] + h[2]) / 2 > x : (v[1] + v[3]) / 2 > y);
        switch (slot) {
            case LEFT:
                return sideBySide && (!cut || second) ? new int[] {0, 0, x, sh} : null;
            case RIGHT:
                return sideBySide && !second ? new int[] {x, 0, sw, sh} : null;
            case TOP:
                return !sideBySide && (!cut || second) ? new int[] {0, 0, sw, y} : null;
            case BOTTOM:
                return !sideBySide && !second ? new int[] {0, y, sw, sh} : null;
            case TOP_LEFT:
                return cut && !second ? new int[] {0, 0, x, y} : null;
            case TOP_RIGHT:
                return cut && second == sideBySide ? new int[] {x, 0, sw, y} : null;
            case BOTTOM_LEFT:
                return cut && second != sideBySide ? new int[] {0, y, x, sh} : null;
            case BOTTOM_RIGHT:
                return cut && second ? new int[] {x, y, sw, sh} : null;
            default:
                return null;
        }
    }

    /** The slot of the part of a split screen that holds a point, or null without a divider. */
    static String partAt(int x, int y, int[][] dividers, int sw, int sh) {
        for (String slot : ALL) {
            int[] p = part(slot, dividers, sw, sh);
            if (p != null && contains(p[0], p[1], p[2], p[3], x, y)) return slot;
        }
        return null;
    }

    /**
     * Whether a window ends at every divider. Without that a window of nearly the whole screen lies over
     * the split; with it, it is the large app of one that is divided 90 to 10.
     */
    static boolean endsAtDividers(int left, int top, int right, int bottom, int[][] dividers) {
        for (int[] d : dividers) {
            boolean upright = d[3] - d[1] > d[2] - d[0];
            if (upright ? left < d[0] && right > d[2] : top < d[1] && bottom > d[3]) return false;
        }
        return true;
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
