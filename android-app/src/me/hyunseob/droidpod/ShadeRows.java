package me.hyunseob.droidpod;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.ArrayList;
import java.util.List;

/** {@link GuardRows} on the windows of this phone: what the walks leave out, and what an input may not reach. */
final class ShadeRows implements GuardRows.Tree<AccessibilityNodeInfo> {
    private final PhoneAccessibilityService service;

    private ShadeRows(PhoneAccessibilityService service) {
        this.service = service;
    }

    private static final GuardRows<AccessibilityNodeInfo> NONE = new GuardRows<>(null, GuardRows.Known.NOTHING);

    /** The rows for one look at the screen. They cost nothing while no protected app has a notification. */
    static GuardRows<AccessibilityNodeInfo> look(PhoneAccessibilityService service, boolean guardOn) {
        GuardRows.Known known = guardOn ? NotificationBridgeService.known(service) : GuardRows.Known.NOTHING;
        return known == GuardRows.Known.NOTHING ? NONE : new GuardRows<>(new ShadeRows(service), known);
    }

    /** Refuses an action on n when n is in such a row, or dismisses it. Looks again: n may be from an older tree. */
    static void refuse(PhoneAccessibilityService service, AccessibilityNodeInfo n) throws BridgeException {
        if (n == null || !isSystemUi(n)) return;
        GuardRows<AccessibilityNodeInfo> rows = look(service, Prefs.sensitiveGuardEnabled(service));
        refuse(rows, rows.of(n));
    }

    /** Refuses a touch at a point of window w, the topmost one there. */
    static void refuse(PhoneAccessibilityService service, AccessibilityWindowInfo w, int x, int y) throws BridgeException {
        GuardRows<AccessibilityNodeInfo> rows = look(service, Prefs.sensitiveGuardEnabled(service));
        if (rows == NONE) return;
        AccessibilityNodeInfo root = Ask.root(w);
        if (root != null && isSystemUi(root)) refuse(rows, rows.at(root, x, y));
    }

    /** The refusal while it is not known whose notification a row shows, see {@link GuardRows.Known#unsure}. */
    static BridgeException unsure() {
        return BridgeException.guarded("blocked_notification", "Android has not connected " + Edition.NAME
                        + "'s notification listener, so it cannot tell which notifications belong to protected apps.")
                .put("hint", "Right after a start that takes a second or two: wait a moment, then retry. If it stays so, "
                        + "phone_status.issues says what the user can do. phone_get_tree still reads this screen, without such notifications.");
    }

    private static void refuse(GuardRows<?> rows, GuardRows.Reach reach) throws BridgeException {
        if (reach != GuardRows.Reach.NOTHING && rows.isUnsure()) throw unsure();
        if (reach == GuardRows.Reach.ROW) {
            throw BridgeException.guarded("blocked_notification",
                    "This is a notification from an app protected by Sensitive App Guard.");
        }
        if (reach == GuardRows.Reach.CLEAR_ALL) {
            throw BridgeException.guarded("blocked_notification",
                    "This would also dismiss a notification from an app protected by Sensitive App Guard.");
        }
    }

    static boolean isSystemUi(AccessibilityNodeInfo n) {
        CharSequence pkg = n.getPackageName();
        return pkg != null && PhoneAccessibilityService.SYSTEM_UI.contentEquals(pkg);
    }

    @Override
    public String id(AccessibilityNodeInfo n) {
        String id = n.getViewIdResourceName();
        return id == null ? "" : id;
    }

    @Override
    public List<String> says(AccessibilityNodeInfo n) {
        List<String> out = new ArrayList<>();
        add(out, n.getText());
        // An icon is named after its app wherever it stands.
        if (!service.isIcon(n)) add(out, n.getContentDescription());
        add(out, n.getHintText());
        add(out, NodeFields.name(n));
        return out;
    }

    private static void add(List<String> out, CharSequence s) {
        if (s != null && s.length() > 0) out.add(s.toString());
    }

    @Override
    public AccessibilityNodeInfo parent(AccessibilityNodeInfo n) {
        return Ask.parent(n);
    }

    @Override
    public List<AccessibilityNodeInfo> children(AccessibilityNodeInfo n) {
        int count = n.getChildCount();
        List<AccessibilityNodeInfo> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo c = Ask.child(n, i);
            if (c != null) out.add(c);
        }
        return out;
    }

    @Override
    public boolean scrolls(AccessibilityNodeInfo n) {
        return PhoneAccessibilityService.isListLike(n);
    }

    @Override
    public boolean visible(AccessibilityNodeInfo n) {
        return n.isVisibleToUser();
    }

    @Override
    public int[] bounds(AccessibilityNodeInfo n) {
        Rect b = new Rect();
        n.getBoundsInScreen(b);
        return new int[] {b.left, b.top, b.right, b.bottom};
    }

    @Override
    public boolean small(AccessibilityNodeInfo n) {
        Rect b = new Rect();
        n.getBoundsInScreen(b);
        return (long) b.width() * b.height() <= service.halfScreenArea();
    }
}
