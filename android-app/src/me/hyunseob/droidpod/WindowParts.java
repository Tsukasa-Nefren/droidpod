package me.hyunseob.droidpod;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Predicate;

/**
 * Tells whether two windows belong to the same part of the screen, so that an
 * agent keeps its half of a split screen whatever the other agent calls a
 * window there. Dialogs, menus and prompts belong to the half they are in;
 * Android lists them as windows of their own, often instead of the window
 * below. Pure Java so the plain-JVM tests cover the edge cases.
 */
final class WindowParts {
    enum Kind { APP, DIVIDER, OTHER }

    static final class Win {
        final int id;
        final Kind kind;
        final String pkg;
        final int left, top, right, bottom;

        Win(int id, Kind kind, String pkg, int left, int top, int right, int bottom) {
            this.id = id;
            this.kind = kind;
            this.pkg = pkg;
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }

        int x() {
            return (left + right) / 2;
        }

        int y() {
            return (top + bottom) / 2;
        }
    }

    /** The screen as it is now. */
    static final class Layout {
        /** Topmost first. */
        final List<Win> windows;
        final int width, height;
        /** Whether a package is an app of its own, not a prompt or a picker another app brings up. */
        final Predicate<String> launchable;

        Layout(List<Win> windows, int width, int height, Predicate<String> launchable) {
            this.windows = windows;
            this.width = width;
            this.height = height;
            this.launchable = launchable;
        }

        String slot(Win w) {
            return WindowSlots.slot(w.left, w.top, w.right, w.bottom, width, height);
        }
    }

    private static final int REMEMBERED = 64;
    /** The app windows agents were told about, the newest last: a closed one still says which half it was in. */
    private final LinkedHashMap<Integer, Win> seen = new LinkedHashMap<>();
    private int seenWidth, seenHeight;
    /** Whose windows these are: unlike their places, still right when the screen has changed its size. */
    private final LinkedHashMap<Integer, String> apps = new LinkedHashMap<>();

    synchronized void saw(Win w, int width, int height) {
        if (width != seenWidth || height != seenHeight) seen.clear();
        seenWidth = width;
        seenHeight = height;
        if (w.kind != Kind.APP) return;
        seen.remove(w.id);
        seen.put(w.id, w);
        if (seen.size() > REMEMBERED) seen.remove(seen.keySet().iterator().next());
        String app = apps.remove(w.id);
        apps.put(w.id, w.pkg == null ? app : w.pkg);
        if (apps.size() > REMEMBERED) apps.remove(apps.keySet().iterator().next());
    }

    /** Where a window that is not listed now was or would be, or null when nothing says so. */
    synchronized Win absent(Layout l, Integer id, String slot, String pkg) {
        if (id != null || slot == null) {
            Win last = null;
            for (Win w : seen.values()) {
                if (id != null ? w.id == id : w.pkg != null && w.pkg.equals(pkg)) last = w;
            }
            return seenWidth == l.width && seenHeight == l.height ? last : null;
        }
        String side;
        int x = l.width / 2, y = l.height / 2;
        switch (slot) {
            case WindowSlots.LEFT: side = "L"; break;
            case WindowSlots.RIGHT: side = "R"; break;
            case WindowSlots.TOP: side = "T"; break;
            case WindowSlots.BOTTOM: side = "B"; break;
            case WindowSlots.TOP_LEFT: side = "LT"; break;
            case WindowSlots.TOP_RIGHT: side = "RT"; break;
            case WindowSlots.BOTTOM_LEFT: side = "LB"; break;
            case WindowSlots.BOTTOM_RIGHT: side = "RB"; break;
            default: return null;
        }
        if (side.indexOf('L') >= 0) x = l.width / 4;
        if (side.indexOf('R') >= 0) x = l.width * 3 / 4;
        if (side.indexOf('T') >= 0) y = l.height / 4;
        if (side.indexOf('B') >= 0) y = l.height * 3 / 4;
        return side.equals(sides(l, x, y)) ? new Win(-1, Kind.APP, null, x, y, x, y) : null;
    }

    /**
     * Whether a window that is not listed now can be in the part of the screen
     * own is in. Only a clear no is one: it was in another part, or its half
     * or quarter is gone, because own has taken the place or the split was
     * turned or divided differently.
     */
    synchronized boolean mayBeIn(Layout l, Win own, Integer id, String slot, String pkg) {
        Win was = absent(l, id, slot, pkg);
        int size = 0, x = 0, y = 0;
        if (id != null || slot == null) {
            if (was != null && !(was.pkg != null && was.pkg.equals(own.pkg))) {
                size = share(l.slot(was));
                x = was.x();
                y = was.y();
            }
        } else {
            size = share(slot);
            x = slot.endsWith(WindowSlots.LEFT) ? l.width / 4 : slot.endsWith(WindowSlots.RIGHT) ? l.width * 3 / 4 : l.width / 2;
            y = slot.startsWith(WindowSlots.TOP) ? l.height / 4 : slot.startsWith(WindowSlots.BOTTOM) ? l.height * 3 / 4 : l.height / 2;
        }
        if (size > 0 && own.kind == Kind.APP && share(l.slot(own)) > size
                && WindowSlots.contains(own.left, own.top, own.right, own.bottom, x, y)) return false;
        if (was == null && id == null && slot != null && own.kind == Kind.APP && divided(l) && isPart(slot)) {
            for (Win w : placesOf(l, slot, pkg)) if (same(l, own, w)) return true;
            return false;
        }
        // Only the divider says where a half is now, but while the shade hides it the name still says as much.
        if (was == null && id == null && slot != null && !divided(l) && isPart(slot)) {
            boolean half = share(slot) == 2, wide = half && !slot.endsWith(WindowSlots.LEFT) && !slot.endsWith(WindowSlots.RIGHT);
            int w = wide ? l.width / 2 : l.width / 4, h = half && !wide ? l.height / 2 : l.height / 4;
            was = new Win(-1, Kind.APP, null, x - w, y - h, x + w, y + h);
        }
        // Nothing says where it was, as after a fold. It may be below a prompt or a picker, which it can have
        // brought up itself, but not where another app of its own fills the place.
        String app = id == null ? pkg : apps.get(id);
        if (was == null && (id != null || slot == null) && app != null && own.kind == Kind.APP && own.pkg != null
                && !own.pkg.equals(app) && share(slot(l, own, dividers(l))) > 0 && l.launchable.test(own.pkg)) return false;
        return was == null || same(l, own, was);
    }

    /** Whether a window that is not listed now is certainly gone: it had a part of the screen, and another app fills all of it. */
    synchronized boolean gone(Layout l, Integer id, String slot, String pkg) {
        Win was = absent(l, id, slot, pkg);
        String app = pkg != null ? pkg : was == null ? null : was.pkg;
        if (!isPart(id == null && slot != null ? slot : was == null ? WindowSlots.FLOATING : l.slot(was))) return false;
        boolean full = false;
        for (Win w : l.windows) {
            if (w.kind != Kind.APP) continue;
            if (app != null && app.equals(w.pkg)) return false;
            full |= WindowSlots.FULL.equals(l.slot(w)) && w.pkg != null && l.launchable.test(w.pkg);
        }
        return full;
    }

    /**
     * What a half or quarter that no window fills stands for in this split: the windows of the app named with
     * it, else that part or, when the half was cut in two, both its quarters. Nothing when the split has no such part.
     */
    private static List<Win> placesOf(Layout l, String slot, String pkg) {
        List<Win> found = new ArrayList<>();
        for (Win w : l.windows) if (pkg != null && w.kind == Kind.APP && pkg.equals(w.pkg)) found.add(w);
        if (!found.isEmpty()) return found;
        int[][] dividers = dividers(l);
        for (String s : WindowSlots.ALL) {
            boolean quarter = share(slot) == 2 && (s.startsWith(slot + "_") || s.endsWith("_" + slot));
            int[] p = s.equals(slot) || quarter ? WindowSlots.part(s, dividers, l.width, l.height) : null;
            if (p == null) continue;
            int x = (p[0] + p[2]) / 2, y = (p[1] + p[3]) / 2;
            found.add(new Win(-1, Kind.APP, null, x, y, x, y));
        }
        // A half is two quarters. One alone is a part of a half in the other direction.
        if (found.size() == 1 && share(slot) == 2 && WindowSlots.part(slot, dividers, l.width, l.height) == null) found.clear();
        return found;
    }

    /** 1 for a quarter of the screen, 2 for a half, 3 for all of it, else 0. */
    private static int share(String slot) {
        if (WindowSlots.FULL.equals(slot)) return 3;
        if (WindowSlots.FLOATING.equals(slot)) return 0;
        return slot.indexOf('_') > 0 ? 1 : 2;
    }

    private static boolean isPart(String slot) {
        return share(slot) == 1 || share(slot) == 2;
    }

    private static boolean divided(Layout l) {
        for (Win w : l.windows) if (w.kind == Kind.DIVIDER) return true;
        return false;
    }

    static boolean same(Layout l, Win a, Win b) {
        if (a.id >= 0 && a.id == b.id) return true;
        // The keyboard, the bars and the notification shade serve whichever app is in use.
        if (a.kind != Kind.APP || b.kind != Kind.APP) return true;
        Win baseA = base(l, a), baseB = base(l, b);
        boolean ownA = floatsAlone(l, a, baseA), ownB = floatsAlone(l, b, baseB);
        if (ownA || ownB) return ownA && ownB && a.pkg.equals(b.pkg);
        // A heads-up notification or the shade covers the whole screen, and Android then leaves out the
        // divider and the apps below. A window that was a half or a quarter is still where it was.
        if (!divided(l)) {
            if (baseA == null && isPart(l.slot(a))) baseA = a;
            if (baseB == null && isPart(l.slot(b))) baseB = b;
        }
        if (baseA != null && baseB != null && apart(baseA, baseB)) return false;
        return sides(l, a, baseA).equals(sides(l, b, baseB));
    }

    /**
     * The window that fills the part of the screen w is in, or null while a dialog hides it. One of w's own app
     * before others: the home screen can lie behind several apps.
     */
    private static Win base(Layout l, Win w) {
        List<Win> there = filling(l, w, 0);
        for (int i = there.size() - 1; i >= 0; i--) if (ofApp(there.get(i), w)) return there.get(i);
        if (!there.isEmpty()) return there.get(there.size() - 1);
        // Over the gap between two halves there is none. A dialog belongs to its app there, and an app floats over both.
        there = filling(l, w, Math.max(l.width, l.height) / 50);
        if (there.size() < 2) return null;
        Win own = null;
        for (Win o : there) {
            if (!ofApp(o, w)) continue;
            if (own != null) return null;
            own = o;
        }
        return own != null ? own : floatsAlone(l, w, there.get(0)) ? there.get(0) : null;
    }

    /** The windows that fill a part of the screen and hold the middle of w, or come that near to it; topmost first. */
    private static List<Win> filling(Layout l, Win w, int near) {
        List<Win> found = new ArrayList<>();
        int[][] dividers = dividers(l);
        for (Win o : l.windows) {
            if (o.kind == Kind.APP && WindowSlots.contains(o.left - near, o.top - near, o.right + near, o.bottom + near, w.x(), w.y())
                    && !WindowSlots.FLOATING.equals(slot(l, o, dividers))) found.add(o);
        }
        return found;
    }

    private static boolean ofApp(Win o, Win w) {
        return w.pkg != null && w.pkg.equals(o.pkg);
    }

    /** An app in a pop-up window over another app, as opposed to a dialog of that app. */
    private static boolean floatsAlone(Layout l, Win w, Win base) {
        return base != null && base.id != w.id && w.pkg != null && !w.pkg.equals(base.pkg)
                && WindowSlots.FLOATING.equals(slot(l, w, dividers(l))) && l.launchable.test(w.pkg);
    }

    /** The slot of a window that is there now; {@link Layout#slot} is for one that was there before the split changed. */
    private static String slot(Layout l, Win w, int[][] dividers) {
        return WindowSlots.slot(w.left, w.top, w.right, w.bottom, dividers, l.width, l.height);
    }

    private static int[][] dividers(Layout l) {
        return l.windows.stream().filter(w -> w.kind == Kind.DIVIDER)
                .map(w -> new int[] {w.left, w.top, w.right, w.bottom}).toArray(int[][]::new);
    }

    private static boolean apart(Win a, Win b) {
        long w = Math.min(a.right, b.right) - Math.max(a.left, b.left);
        long h = Math.min(a.bottom, b.bottom) - Math.max(a.top, b.top);
        if (w <= 0 || h <= 0) return true;
        long small = Math.min((long) (a.right - a.left) * (a.bottom - a.top), (long) (b.right - b.left) * (b.bottom - b.top));
        return w * h * 10 < small;
    }

    /** The sides w is on: those of its base when w itself lies over the gap. */
    private static String sides(Layout l, Win w, Win base) {
        Win at = base == null || WindowSlots.contains(base.left, base.top, base.right, base.bottom, w.x(), w.y()) ? w : base;
        return sides(l, at.x(), at.y());
    }

    /**
     * The side of each split-screen divider a point is on: L or R, then T or B;
     * empty without a divider. Android gives only the handle of a divider, which
     * is longer along the divider and sits at its middle. With three apps the
     * second divider runs through one side of the first, so its handle is off
     * the middle of the screen, and it says nothing about the other side.
     */
    private static String sides(Layout l, int x, int y) {
        StringBuilder out = new StringBuilder();
        for (int pass = 0; pass < 2; pass++) {
            boolean vertical = pass == 0;
            for (Win d : l.windows) {
                if (d.kind != Kind.DIVIDER || upright(d) != vertical || !reaches(l, d, x, y)) continue;
                out.append(vertical ? (x < d.x() ? 'L' : 'R') : (y < d.y() ? 'T' : 'B'));
            }
        }
        return out.toString();
    }

    private static boolean upright(Win d) {
        return d.bottom - d.top > d.right - d.left;
    }

    private static boolean reaches(Layout l, Win d, int x, int y) {
        if (centred(l, d)) return true;
        for (Win o : l.windows) {
            if (o.kind != Kind.DIVIDER || upright(o) == upright(d) || !centred(l, o)) continue;
            if (upright(o) ? (x < o.x()) != (d.x() < o.x()) : (y < o.y()) != (d.y() < o.y())) return false;
        }
        return true;
    }

    private static boolean centred(Layout l, Win d) {
        return upright(d) ? Math.abs(d.y() - l.height / 2) * 10 <= l.height
                : Math.abs(d.x() - l.width / 2) * 10 <= l.width;
    }
}
