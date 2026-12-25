package me.hyunseob.droidpod;

import android.graphics.Rect;
import android.os.Bundle;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction;

/**
 * Scrolls a ListView or GridView up by naming the row to go to.
 *
 * <p>Their own "scroll up" action moves by a whole page. When less than that
 * is left above, the list reaches its first row in the middle of the motion,
 * and Android's AbsListView then takes the speed it still has for a fling the
 * other way: the list runs down again, by a random distance and often back to
 * where it was. Going to a row moves exactly as far as that row and stops.
 */
final class ListScroll {
    private ListScroll() {
    }

    /** The first and the last row on screen, or null when node is no such list. */
    static int[] rows(AccessibilityNodeInfo node) {
        CharSequence cls = node.getClassName();
        if (cls == null || !cls.toString().matches("android\\.widget\\.(List|Grid|ExpandableList)View")
                || !node.getActionList().contains(AccessibilityAction.ACTION_SCROLL_TO_POSITION)) return null;
        int first = Integer.MAX_VALUE;
        int last = -1;
        Rect b = new Rect();
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo row = Ask.child(node, i);
            AccessibilityNodeInfo.CollectionItemInfo at = row == null ? null : row.getCollectionItemInfo();
            if (at == null) continue;
            row.getBoundsInScreen(b);
            if (b.isEmpty()) continue;
            first = Math.min(first, at.getRowIndex());
            last = Math.max(last, at.getRowIndex());
        }
        return last < 0 ? null : new int[] {first, last};
    }

    /**
     * The row to bring to the top for one page up, or -1 to leave it to the
     * list's own action. The rows at both edges may be cut off, so they do
     * not count as part of the page. A row higher than the list has to be
     * passed in steps, which only the list's own action does.
     */
    static int pageUp(int[] rows) {
        if (rows == null || rows[1] == rows[0]) return -1;
        return Math.max(0, rows[0] - Math.max(1, rows[1] - rows[0] - 1));
    }

    static Bundle to(int row) {
        Bundle args = new Bundle();
        args.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_ROW_INT, row);
        args.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_COLUMN_INT, 0);
        return args;
    }
}
