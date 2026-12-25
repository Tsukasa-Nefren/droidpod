package me.hyunseob.droidpod;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.ArrayDeque;

/** Where the two fingers of a pinch may go: clear of the system bars and on the view that is to zoom. */
final class PinchArea {
    /** Two fingers need at least this much in both directions. */
    static final int MIN_SIZE = 80;
    private static final int MAX_NODES = 400;

    private PinchArea() {
    }

    /** A status bar, navigation bar or taskbar: flat, wide and along the top or bottom edge. A heads-up notification is higher. */
    static boolean isBar(int windowType, Rect b, int screenW, int screenH) {
        int strip = screenH / 10;
        return windowType == AccessibilityWindowInfo.TYPE_SYSTEM && !b.isEmpty()
                && b.width() * 5 >= screenW && (b.bottom <= strip || b.top >= screenH - strip);
    }

    /** Takes a bar, for which {@link #isBar} is true, off the area. */
    static void cutBar(Rect area, Rect bar, int screenH) {
        if (!Rect.intersects(area, bar)) return;
        if (bar.top < screenH / 2) area.top = Math.min(bar.bottom, area.bottom);
        else area.bottom = Math.max(bar.top, area.top);
    }

    /**
     * Leaves of the area what is above or below the keyboard: the side with the line y or, with null, the
     * higher one. One that floats can be anywhere, and most of the screen is free below it then.
     */
    static void cutKeyboard(Rect area, Rect keyboard, Integer y) {
        if (keyboard == null || !Rect.intersects(area, keyboard)) return;
        int above = Math.max(0, keyboard.top - area.top), below = Math.max(0, area.bottom - keyboard.bottom);
        if (y == null ? below > above : y >= keyboard.bottom) area.top = area.bottom - below;
        else area.bottom = area.top + above;
    }

    /** The least a finger is away from the center, sideways and up or down. */
    static int minAxis(Rect area) {
        return Math.max(16, Math.min(area.width(), area.height()) * 5 / 100);
    }

    /** The most it can be away from (x, y). */
    static int maxAxis(Rect area, int x, int y) {
        int minDim = Math.min(area.width(), area.height());
        int half = Math.min(Math.min(x - area.left, area.right - x), Math.min(y - area.top, area.bottom - y));
        return Math.min(half - Math.min(24, minDim / 10), minDim * 42 / 100);
    }

    static boolean hasRoom(Rect area, int x, int y) {
        return maxAxis(area, x, y) >= minAxis(area) + 12;
    }

    static boolean fits(Rect area) {
        return area.width() >= MIN_SIZE && area.height() >= MIN_SIZE;
    }

    /**
     * The part of area that shows the view a pinch at (x, y) zooms, or null: a finger beside it would press
     * a toolbar, and the view would see one finger and only move. A web page or a surface counts from
     * {@link #MIN_SIZE} on. Maps often call themselves a plain View, and so do markers and buttons: such a
     * view has to fill a quarter of the area and to leave room around the point.
     */
    static Rect viewAt(AccessibilityNodeInfo root, int x, int y, Rect area) {
        Rect best = null;
        ArrayDeque<AccessibilityNodeInfo> todo = new ArrayDeque<>();
        if (root != null) todo.add(root);
        Visibility.Looks looks = Visibility.looks();
        for (int seen = 0; seen < MAX_NODES && !todo.isEmpty(); seen++) {
            AccessibilityNodeInfo node = todo.poll();
            Rect r = new Rect();
            node.getBoundsInScreen(r);
            if (!r.contains(x, y)) continue;
            String cls = String.valueOf(node.getClassName());
            cls = cls.substring(cls.lastIndexOf('.') + 1);
            boolean web = cls.endsWith("WebView") || cls.equals("GeckoView");
            boolean surface = web || cls.endsWith("SurfaceView") || cls.endsWith("TextureView") || cls.endsWith("MapView");
            if (node.isVisibleToUser() && (surface || cls.equals("View") || cls.equals("ImageView")) && r.intersect(area)
                    && (surface ? fits(r) : size(r) * 4 >= size(area) && hasRoom(r, x, y))
                    && (best == null || size(r) <= size(best))) {
                best = r;
            }
            if (web) continue; // what is in a page zooms with the page
            for (int i = 0; i < node.getChildCount() && todo.size() < MAX_NODES; i++) {
                AccessibilityNodeInfo kid = Ask.child(node, i);
                if (kid != null && !PhoneAccessibilityService.isProtectedNode(kid)
                        && (kid.isVisibleToUser() || Visibility.opens(node, i, kid, looks))) todo.add(kid);
            }
        }
        return best;
    }

    private static long size(Rect r) {
        return (long) r.width() * r.height();
    }
}
