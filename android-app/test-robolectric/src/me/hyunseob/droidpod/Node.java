package me.hyunseob.droidpod;

import static org.robolectric.Shadows.shadowOf;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.robolectric.util.ReflectionHelpers;

/** One view as another app would report it to the accessibility service; a test builds a screen out of these. */
final class Node {
    final AccessibilityNodeInfo info = AccessibilityNodeInfo.obtain();
    private final List<Node> kids = new ArrayList<>();

    /** A visible, enabled view of the app pkg with the given class and bounds on screen. */
    static Node of(String pkg, String cls, int left, int top, int right, int bottom) {
        Node n = new Node();
        n.info.setPackageName(pkg);
        n.info.setClassName(cls);
        n.info.setBoundsInScreen(new Rect(left, top, right, bottom));
        n.info.setVisibleToUser(true);
        n.info.setEnabled(true);
        return n;
    }

    Node text(String s) {
        info.setText(s);
        return this;
    }

    Node desc(String s) {
        info.setContentDescription(s);
        return this;
    }

    Node hint(String s) {
        info.setHintText(s);
        return this;
    }

    /** The view shows its hint in place of text, as an empty field does. */
    Node showingHint() {
        info.setShowingHintText(true);
        return this;
    }

    Node id(String resourceName) {
        info.setViewIdResourceName(resourceName);
        return this;
    }

    Node click() {
        info.setClickable(true);
        return this;
    }

    Node longClick() {
        info.setLongClickable(true);
        return this;
    }

    Node edit() {
        info.setEditable(true);
        return this;
    }

    Node scroll() {
        info.setScrollable(true);
        return this;
    }

    Node check(boolean checked) {
        info.setCheckable(true);
        info.setChecked(checked);
        return this;
    }

    Node focus() {
        info.setFocused(true);
        return this;
    }

    Node select() {
        info.setSelected(true);
        return this;
    }

    Node disable() {
        info.setEnabled(false);
        return this;
    }

    Node password() {
        info.setPassword(true);
        return this;
    }

    Node inputType(int type) {
        ReflectionHelpers.callInstanceMethod(info, "setSealed", ReflectionHelpers.ClassParameter.from(boolean.class, false));
        info.setInputType(type);
        return this;
    }

    Node state(String s) {
        info.setStateDescription(s);
        return this;
    }

    Node range(float min, float max, float current) {
        info.setRangeInfo(new AccessibilityNodeInfo.RangeInfo(
                AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_FLOAT, min, max, current));
        return this;
    }

    Node error(String s) {
        info.setError(s);
        return this;
    }

    /** The name of a group or list (Android 14). */
    Node title(String s) {
        info.setContainerTitle(s);
        return this;
    }

    Node tooltip(String s) {
        info.setTooltipText(s);
        return this;
    }

    /** A field of Android 16, the way older versions have it: CHECKED (0 no, 1 yes, 2 partially), EXPANDED_STATE (1 to 3) or IS_REQUIRED. */
    Node newer(String field, Object value) {
        String key = "androidx.view.accessibility.AccessibilityNodeInfoCompat." + field + "_KEY";
        if (value instanceof Boolean) info.getExtras().putBoolean(key, (Boolean) value);
        else info.getExtras().putInt(key, (Integer) value);
        return this;
    }

    Node invisible() {
        info.setVisibleToUser(false);
        return this;
    }

    /** A node Compose made, which always offers its semantics id as extra data. */
    Node compose() {
        info.setAvailableExtraData(Collections.singletonList("androidx.compose.ui.semantics.id"));
        return this;
    }

    Node add(Node... children) {
        for (Node k : children) {
            kids.add(k);
            shadowOf(info).addChild(k.info);
        }
        return this;
    }

    List<Node> kids() {
        return kids;
    }

    /** Puts this view and everything under it into a window. */
    void into(AccessibilityWindowInfo window) {
        shadowOf(info).setAccessibilityWindowInfo(window);
        for (Node k : kids) k.into(window);
    }
}
