package me.hyunseob.droidpod;

import android.os.Build;
import android.os.Bundle;
import android.view.accessibility.AccessibilityNodeInfo;

/**
 * What Android 14 and later have a field of a node for. On older versions a web engine or an app built with the
 * Jetpack library puts the same among the extras, under the library's keys.
 */
final class NodeFields {
    private static final String EXTRA = "androidx.view.accessibility.AccessibilityNodeInfoCompat.";
    /** The values of Android's CHECKED_STATE_PARTIAL and EXPANDED_STATE_… */
    private static final int PARTIAL = 2, COLLAPSED = 1, PARTIALLY_EXPANDED = 2, EXPANDED = 3;

    private NodeFields() {
    }

    /**
     * The name of a node that has neither text nor description: that of a group, list or tab bar, which web pages
     * give this way, or the one that a button without words shows on a long press. A field has its hint for that.
     */
    static String name(AccessibilityNodeInfo n) {
        if (n.isEditable() || ScreenTree.isPasswordNode(n)) return "";
        CharSequence title = Build.VERSION.SDK_INT >= 34 ? n.getContainerTitle()
                : n.getExtras().getCharSequence(EXTRA + "CONTAINER_TITLE_KEY");
        String name = ScreenTree.str(title);
        return name.isEmpty() ? ScreenTree.str(n.getTooltipText()) : name;
    }

    /** Of a web page: its text is what is chosen in it, and only the hint says for what. */
    static boolean isDropDown(AccessibilityNodeInfo n) {
        return ScreenTree.str(n.getExtras().getCharSequence("AccessibilityNodeInfo.chromeRole")).startsWith("comboBox");
    }

    /** A text field of a web page that shows a list of choices below or above it. */
    static boolean hasChoices(AccessibilityNodeInfo n) {
        return "textFieldWithComboBox".contentEquals(ScreenTree.str(n.getExtras().getCharSequence("AccessibilityNodeInfo.chromeRole")));
    }

    static boolean partiallyChecked(AccessibilityNodeInfo n) {
        return PARTIAL == (Build.VERSION.SDK_INT >= 36 ? n.getChecked() : n.getExtras().getInt(EXTRA + "CHECKED_KEY"));
    }

    /** What n is or needs besides what it says of itself, in words an agent can act on: "collapsed, required". */
    static String[] states(AccessibilityNodeInfo n) {
        Bundle old = Build.VERSION.SDK_INT >= 36 ? null : n.getExtras();
        int expanded = old == null ? n.getExpandedState() : old.getInt(EXTRA + "EXPANDED_STATE_KEY");
        boolean required = old == null ? n.isFieldRequired() : old.getBoolean(EXTRA + "IS_REQUIRED_KEY");
        String open = expanded == COLLAPSED ? "collapsed" : expanded == PARTIALLY_EXPANDED ? "partially expanded"
                : expanded == EXPANDED ? "expanded" : "";
        return new String[] {partiallyChecked(n) ? "partially checked" : "", open, required ? "required" : ""};
    }
}
