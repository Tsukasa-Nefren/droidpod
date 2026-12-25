package me.hyunseob.droidpod;

import android.graphics.Rect;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Where a gesture by node touches, and which other control of the same window is at that point. A touch goes to
 * whatever is painted on top there: the button of a fixed bar instead of the link below it, the button in the
 * middle of a card instead of the card.
 *
 * <p>Views have a drawing order, so another control counts only when it is drawn over the target. The nodes of a
 * web page have none: there any control at the point counts, and nobody can tell which of the two is on top.
 */
final class TouchPoint {
    /** What all looks at the window may take together. */
    private static final long LOOK_MS = 300;

    int x, y;
    /** Another control at the point, or null. */
    AccessibilityNodeInfo other;
    /** Whether other is drawn over the target for certain, so that a touch would press it. */
    boolean covered;
    /** Whether something of a web page that holds controls, such as the background of a bar, is at the point. */
    boolean under;
    /** The time was over before all of a web page was looked at, so that nobody knows what is at the point. */
    boolean unsure;

    private final AccessibilityNodeInfo target, shown;
    /** The part of the target that is on the screen. */
    private final Rect all;
    private final boolean web, inside;
    private final long until = SystemClock.uptimeMillis() + LOOK_MS;
    private final List<AccessibilityNodeInfo> controls = new ArrayList<>();
    private final List<Rect> places = new ArrayList<>();
    private final List<AccessibilityNodeInfo> groups = new ArrayList<>();

    /**
     * @param root the window's
     * @param label what a selector matched in target, which is where a person would touch it; or null
     * @param all the part of target that is on the screen
     * @param half a control larger than this is no control but what the others lie on
     * @param inside whether a control in the target counts as another one too
     * @param elsewhere whether another part of the target will do when a control is at the first point
     */
    TouchPoint(AccessibilityNodeInfo root, AccessibilityNodeInfo target, AccessibilityNodeInfo label, Rect all,
            long half, boolean inside, boolean elsewhere) {
        this(root, target, label, all, null, half, inside, elsewhere);
    }

    /** @param part of all, to touch in the middle of; or null */
    TouchPoint(AccessibilityNodeInfo root, AccessibilityNodeInfo target, AccessibilityNodeInfo label, Rect all, Rect part,
            long half, boolean inside, boolean elsewhere) {
        this.target = target;
        this.all = all;
        this.inside = inside;
        shown = label != null ? label : target;
        web = ofChrome(target);
        Rect aim = new Rect();
        shown.getBoundsInScreen(aim);
        if (part != null) aim.set(part);
        if (!aim.intersect(all) || aim.width() < 4 || aim.height() < 4) aim.set(all);
        look(root, half, aim.centerX(), aim.centerY());
        at(aim.centerX(), aim.centerY());
        boolean choice = web && isChoice(target);
        for (int i = 0; other == null && !under && i < groups.size(); i++) under = !holds(target, groups.get(i)) && hasControl(groups.get(i))
                && !isBehind(groups.get(i)) && (!choice || isBottomBar(groups.get(i)));
        unsure = web && !under && SystemClock.uptimeMillis() >= until;
        under |= unsure;
        if (other == null || !elsewhere && !covered) return;
        int cx = x, cy = y;
        AccessibilityNodeInfo first = other;
        boolean over = covered;
        if (beside(aim) || beside(all)) return;
        x = cx;
        y = cy;
        other = first;
        covered = over;
    }

    /**
     * The control under root that gets a touch at x, y, or null: the topmost one, as Android offers a touch to the
     * views, from the one drawn last down, and in each to what is in it first.
     */
    static AccessibilityNodeInfo controlAt(AccessibilityNodeInfo root, int x, int y) {
        return root == null ? null : controlAt(root, x, y, SystemClock.uptimeMillis() + LOOK_MS);
    }

    private static AccessibilityNodeInfo controlAt(AccessibilityNodeInfo n, int x, int y, long until) {
        Rect b = new Rect();
        n.getBoundsInScreen(b);
        if (!b.contains(x, y) || SystemClock.uptimeMillis() > until) return null;
        List<AccessibilityNodeInfo> kids = PhoneAccessibilityService.visibleChildren(n);
        Collections.reverse(kids);
        kids.sort((k, other) -> Integer.compare(other.getDrawingOrder(), k.getDrawingOrder()));
        for (AccessibilityNodeInfo k : kids) {
            AccessibilityNodeInfo found = controlAt(k, x, y, until);
            if (found != null) return found;
        }
        return n.isClickable() || n.isEditable() || n.isCheckable() || ScreenTree.longClickable(n) ? n : null;
    }

    /** Whether Chrome or a WebView made the node. Firefox marks everything on a page as clickable, which says nothing. */
    static boolean ofChrome(AccessibilityNodeInfo n) {
        Bundle extras = n.getExtras();
        return extras != null && extras.containsKey("AccessibilityNodeInfo.chromeRole");
    }

    /** What is one thing for whoever clicks it, by the names Chrome has for the roles; the others hold several. */
    private static final Set<String> SINGLE = new HashSet<>(Arrays.asList("link", "button", "toggleButton", "popUpButton", "checkBox",
            "radioButton", "switch", "tab", "menuItem", "menuItemCheckBox", "menuItemRadio", "menuListOption", "listBoxOption",
            "treeItem", "slider", "spinButton", "disclosureTriangle", "labelText"));

    private static final Set<String> CHOICES = new HashSet<>(Arrays.asList("listBoxOption", "menuListOption", "menuItem", "menuItemCheckBox",
            "menuItemRadio"));

    /**
     * Whether n belongs to a choice of a list or menu that a page has opened over itself. The page often closes that as
     * soon as something in it gets the focus, and the click action gives it the focus first; a touch does not.
     */
    static boolean isChoice(AccessibilityNodeInfo n) {
        int up = 0;
        for (AccessibilityNodeInfo p = n; p != null && up++ < 4 && ofChrome(p); p = Ask.parent(p)) if (CHOICES.contains(role(p))) return true;
        return false;
    }

    static String role(AccessibilityNodeInfo n) {
        return ofChrome(n) ? String.valueOf(n.getExtras().getCharSequence("AccessibilityNodeInfo.chromeRole")) : "";
    }

    /**
     * What the click action on n is for, when holder is what listens to clicks: a page that does so for a whole calendar
     * asks which day was clicked. Chrome clicks elements only, not the text in them. A field gets the focus from a click
     * on itself, and none from one on a paragraph in it.
     */
    static AccessibilityNodeInfo element(AccessibilityNodeInfo n, AccessibilityNodeInfo holder) {
        if (holder.isEditable() || SINGLE.contains(role(holder)) || !holds(holder, n)) return holder;
        AccessibilityNodeInfo at = n;
        while (!at.equals(holder) && (role(at).equals("staticText") || role(at).equals("inlineTextBox"))) at = Ask.parent(at);
        return at;
    }

    private void look(AccessibilityNodeInfo root, long half, int px, int py) {
        Set<AccessibilityNodeInfo> holders = new HashSet<>();
        holders.add(target);
        int up = 0;
        for (AccessibilityNodeInfo n = shown; n != null && up++ < 64; n = Ask.parent(n)) holders.add(n);
        boolean[] past = {false};
        PhoneAccessibilityService.walk(root, n -> {
            if (n.equals(target)) past[0] = true;
            boolean control = isControl(n);
            if (!control && !web || Visibility.isOffscreen(n)) return true;
            Rect b = new Rect();
            n.getBoundsInScreen(b);
            // A large control before the target is the page it lies on. One after it, on a web page, is an advert or a
            // question laid over the page.
            boolean over = web && control && past[0];
            if (area(b) > half && !over || !Rect.intersects(b, all) || holders.contains(n)) return true;
            // A row that its list cuts off reaches on under the bar below, by its bounds alone.
            if (web) Visibility.clip(n, b);
            if (web && !Rect.intersects(b, all)) return true;
            if (!control) {
                if (b.contains(px, py) && n.getChildCount() > 0) groups.add(n);
            } else {
                controls.add(n);
                places.add(b);
            }
            return true;
        }, until);
    }

    private boolean isControl(AccessibilityNodeInfo n) {
        return n.isClickable() || n.isEditable() || web && n.isCheckable();
    }

    private boolean hasControl(AccessibilityNodeInfo group) {
        boolean[] found = {false};
        PhoneAccessibilityService.walk(group, n -> !(found[0] = isControl(n)), until);
        return found[0];
    }

    /**
     * Whether the target is surely on top of group: a calendar or a menu that a page has opened over itself is a small
     * part that comes after the large one below it. A bar over what the target is in is itself the small part, and one
     * that belongs to the large part but reaches out of it, over the footer below that, is fixed on the screen.
     */
    private boolean isBehind(AccessibilityNodeInfo group) {
        List<AccessibilityNodeInfo> line = new ArrayList<>();
        for (AccessibilityNodeInfo n = target; n != null && line.size() < 64; n = Ask.parent(n)) line.add(n);
        AccessibilityNodeInfo part = group, both = Ask.parent(group);
        for (int up = 0; up < 64 && both != null && !line.contains(both); up++) {
            part = both;
            both = Ask.parent(both);
        }
        int at = both == null ? 0 : line.indexOf(both);
        if (at < 1) return false;
        AccessibilityNodeInfo own = line.get(at - 1);
        Rect r = new Rect();
        both.getBoundsInScreen(r);
        long page = area(r);
        part.getBoundsInScreen(r);
        if (!r.contains(x, y)) return false;
        long below = area(r);
        own.getBoundsInScreen(r);
        if (below * 2 <= page || area(r) * 2 >= below) return false;
        for (AccessibilityNodeInfo n : PhoneAccessibilityService.visibleChildren(both)) {
            if (n.equals(part)) return true;
            if (n.equals(own)) return false;
        }
        return false;
    }

    /**
     * Whether group is as wide as the page and ends right where the page's view does, as a notice fixed there. A row of
     * the page that the view cuts off goes on below it.
     */
    private boolean isBottomBar(AccessibilityNodeInfo group) {
        AccessibilityNodeInfo page = target;
        int up = 0;
        for (AccessibilityNodeInfo n = target; n != null && up++ < 64 && ofChrome(n); n = Ask.parent(n)) page = n;
        Rect view = new Rect(), b = new Rect();
        page.getBoundsInScreen(view);
        group.getBoundsInScreen(b);
        return b.width() * 10L >= view.width() * 9L && Math.abs(Visibility.bottom(group, b) - view.bottom) <= 2;
    }

    /** Moves the point, and works out what is there. */
    private void at(int px, int py) {
        x = px;
        y = py;
        other = null;
        covered = false;
        for (int i = 0; i < controls.size(); i++) {
            if (!places.get(i).contains(px, py)) continue;
            AccessibilityNodeInfo n = controls.get(i);
            Boolean over = PhoneAccessibilityService.drawnOver(n, target);
            if (over == null && holds(target, n)) {
                Rect part = new Rect(places.get(i));
                // A control that fills most of the target is what the target is there for: a link in its list item. In a text it is a card.
                if (!inside || !part.intersect(all) || area(part) * 2 > area(all) && !(target.isEditable() && SINGLE.contains(role(n)))) continue;
            } else if (over == null ? !web : !over || !isAnother(n, places.get(i))) {
                continue;
            }
            other = n;
            covered = over != null;
            if (covered) return;
        }
    }

    /** Moves the point to the largest part of area beside the control that is there, unless that is taken as well. */
    private boolean beside(Rect area) {
        Rect b = places.get(controls.indexOf(other));
        Rect best = null;
        for (Rect r : new Rect[] {new Rect(area.left, area.top, b.left, area.bottom), new Rect(b.right, area.top, area.right, area.bottom),
                new Rect(area.left, area.top, area.right, b.top), new Rect(area.left, b.bottom, area.right, area.bottom)}) {
            if (r.intersect(area) && r.width() >= Visibility.MIN_FREE && r.height() >= Visibility.MIN_FREE
                    && (best == null || area(r) > area(best))) best = r;
        }
        if (best == null) return false;
        AccessibilityNodeInfo was = other;
        at(best.centerX(), best.centerY());
        if (other == null) return true;
        other = was;
        return false;
    }

    /**
     * Whether a control drawn over the target does something else. Apps lay a view over the texts of a row or card,
     * which takes the touches for them: it is no button and says nothing, says the same, lies beside the text it
     * covers in the same layout, or fills most of what holds them both.
     */
    private boolean isAnother(AccessibilityNodeInfo n, Rect b) {
        String name = name(n), own = name(shown);
        if (name.isEmpty() ? !String.valueOf(n.getClassName()).endsWith("Button")
                : !own.isEmpty() && (name.contains(own) || own.contains(name))) return false;
        Rect text = new Rect();
        shown.getBoundsInScreen(text);
        AccessibilityNodeInfo both = Ask.parent(n);
        if (both != null && both.equals(Ask.parent(shown)) && b.contains(text)) return false;
        for (int up = 0; up < 64 && both != null && !holds(both, target); up++) both = Ask.parent(both);
        if (both == null) return true;
        Rect r = new Rect();
        both.getBoundsInScreen(r);
        return area(b) * 2 < area(r);
    }

    /** What n shows, or the first thing something in it does. */
    private String name(AccessibilityNodeInfo n) {
        String[] found = {""};
        PhoneAccessibilityService.walk(n, k -> {
            String[] td = PhoneAccessibilityService.shownText(k);
            found[0] = Selector.norm(td[0] + " " + td[1]).trim();
            return found[0].isEmpty();
        }, until);
        return found[0];
    }

    private static boolean holds(AccessibilityNodeInfo holder, AccessibilityNodeInfo n) {
        int up = 0;
        for (AccessibilityNodeInfo p = n; p != null && up++ < 64; p = Ask.parent(p)) if (p.equals(holder)) return true;
        return false;
    }

    private static long area(Rect r) {
        return (long) r.width() * r.height();
    }
}
