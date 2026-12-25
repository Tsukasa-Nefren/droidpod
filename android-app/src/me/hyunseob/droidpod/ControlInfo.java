package me.hyunseob.droidpod;

import android.content.res.Resources;
import android.os.Build;
import android.view.accessibility.AccessibilityNodeInfo;
import java.math.BigDecimal;
import java.math.RoundingMode;
import org.json.JSONObject;

/**
 * What a control says about itself besides its label: its state ("Turbo is
 * charging"), its value (50 of 0 to 200) and the error it shows ("Not a valid
 * address"). It changes while nothing else on the screen does, so it is no
 * part of what node ids and the settle checks compare.
 */
final class ControlInfo {
    static final int MAX_CHARS = 120;
    /** The words Android itself gives a switch or a tab, which checked and selected already say. */
    private static final String[] DEFAULT_STATES = {
        "capital_on", "capital_off", "checked", "not_checked", "selected", "not_selected",
    };

    String state = "";
    /** More of its state, in words of DroidPod's own; see {@link NodeFields#states}. */
    String[] states = {};
    String error = "";
    boolean ranged;
    float value, min, max;

    /** What node reports, unfiltered, or null when it reports nothing. Of a password field nothing the app wrote is read. */
    static ControlInfo read(AccessibilityNodeInfo node, boolean password) {
        ControlInfo c = new ControlInfo();
        c.states = NodeFields.states(node);
        if (password) return c.hasStates() ? c : null;
        if (Build.VERSION.SDK_INT >= 30) c.state = ScreenTree.str(node.getStateDescription());
        if (!c.state.isEmpty() && (node.isCheckable() || node.isSelected()) && isDefaultState(c.state)) c.state = "";
        c.error = ScreenTree.str(node.getError());
        AccessibilityNodeInfo.RangeInfo r = node.getRangeInfo();
        // A bar that only turns, without an end, has no value to tell.
        if (r != null && finite(r.getCurrent()) && finite(r.getMin()) && finite(r.getMax()) && r.getMax() > r.getMin()) {
            c.ranged = true;
            c.value = r.getCurrent();
            c.min = r.getMin();
            c.max = r.getMax();
        }
        return c.state.isEmpty() && c.error.isEmpty() && !c.ranged && !c.hasStates() ? null : c;
    }

    private boolean hasStates() {
        for (String s : states) if (!s.isEmpty()) return true;
        return false;
    }

    private static boolean finite(float f) {
        return !Float.isNaN(f) && !Float.isInfinite(f);
    }

    private static boolean isDefaultState(String s) {
        Resources res = Resources.getSystem();
        for (String name : DEFAULT_STATES) {
            int id = res.getIdentifier(name, "string", "android");
            if (id != 0 && s.equalsIgnoreCase(res.getString(id).trim())) return true;
        }
        return false;
    }

    /** Whether label already says state, as a word of its own: "Airplane mode, Off" says "Off", "Connection" not "On". */
    static boolean says(String label, String state) {
        int n = state.length();
        for (int i = 0; n > 0 && i + n <= label.length(); i++) {
            if (label.regionMatches(true, i, state, 0, n)
                    && (i == 0 || !Character.isLetterOrDigit(label.charAt(i - 1)))
                    && (i + n == label.length() || !Character.isLetterOrDigit(label.charAt(i + n)))) {
                return true;
            }
        }
        return false;
    }

    /** The state worth telling next to the labels n already shows; empty when there is none. */
    static String state(ScreenTree.N n) {
        if (n.info == null) return "";
        String all = isTold(n, n.info.state) ? "" : n.info.state;
        // A box without a name around others has it too, such as the notifications folded into one row of the shade.
        if (!n.clickable && !n.editable && !n.checkable && n.text.isEmpty() && n.desc.isEmpty()) return all;
        for (String s : n.info.states) {
            if (!s.isEmpty() && !isTold(n, s) && !says(all, s)) all += all.isEmpty() ? s : ", " + s;
        }
        return all;
    }

    private static boolean isTold(ScreenTree.N n, String s) {
        return says(ScreenTree.label(n), s) || says(n.desc, s) || says(n.hint, s);
    }

    /** Whether n has anything of this to tell. */
    static boolean reports(ScreenTree.N n) {
        return n.info != null && (n.info.ranged || !n.info.error.isEmpty() || !state(n).isEmpty());
    }

    private static BigDecimal number(float f) {
        BigDecimal d = new BigDecimal(Float.toString(f)).setScale(4, RoundingMode.HALF_UP).stripTrailingZeros();
        return d.scale() < 0 ? d.setScale(0) : d;
    }

    /** state="…" value=50/0..200 error="…" */
    static void append(StringBuilder sb, ScreenTree.N n) {
        if (n.info == null) return;
        String state = state(n);
        if (!state.isEmpty()) sb.append(" state=\"").append(ScreenTree.oneLine(state, MAX_CHARS)).append('"');
        if (n.info.ranged) {
            sb.append(" value=").append(number(n.info.value).toPlainString()).append('/')
                    .append(number(n.info.min).toPlainString()).append("..").append(number(n.info.max).toPlainString());
        }
        if (!n.info.error.isEmpty()) {
            sb.append(" error=\"").append(ScreenTree.oneLine(n.info.error, MAX_CHARS)).append('"');
        }
    }

    static void putJson(JSONObject o, ScreenTree.N n) throws Exception {
        if (n.info == null) return;
        String state = state(n);
        if (!state.isEmpty()) o.put("state", ScreenTree.clip(state, MAX_CHARS));
        if (n.info.ranged) {
            o.put("value", number(n.info.value).doubleValue());
            o.put("value_min", number(n.info.min).doubleValue());
            o.put("value_max", number(n.info.max).doubleValue());
        }
        if (!n.info.error.isEmpty()) o.put("error", ScreenTree.clip(n.info.error, MAX_CHARS));
    }
}
