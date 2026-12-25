package me.hyunseob.droidpod;

import android.graphics.Rect;
import android.os.Build;
import android.os.SystemClock;
import android.text.InputType;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The tree a client reads: how one accessibility node is described, which
 * nodes of a window become lines, and how a line is written. It reads nodes
 * and nothing else; windows, node ids and Sensitive App Guard's decisions
 * stay in {@link PhoneAccessibilityService}.
 */
final class ScreenTree {
    private ScreenTree() {
    }

    private static final int MAX_DEPTH = 60;
    /** A few pixels peeking out from under a bar are not a usable target. */
    static final int MIN_SIDE = 6;

    // ---------------------------------------------------------------- small helpers

    static String str(CharSequence cs) {
        return cs == null ? "" : cs.toString().trim();
    }

    static String clip(String s, int max) {
        return s.length() > max ? s.substring(0, max) + "…" : s;
    }

    static String shortClass(CharSequence cls) {
        String c = cls == null ? "" : cls.toString();
        int dot = c.lastIndexOf('.');
        if (dot >= 0) c = c.substring(dot + 1);
        return c.isEmpty() ? "View" : c;
    }

    static String shortResId(String resId) {
        if (resId == null) return "";
        int slash = resId.indexOf('/');
        return slash >= 0 ? resId.substring(slash + 1) : resId;
    }

    static JSONArray boundsJson(Rect r) {
        JSONArray a = new JSONArray();
        a.put(r.left);
        a.put(r.top);
        a.put(r.right);
        a.put(r.bottom);
        return a;
    }

    // ---------------------------------------------------------------- node model

    static boolean isPasswordNode(AccessibilityNodeInfo n) {
        return n.isPassword() || isPasswordInputType(n.getInputType());
    }

    static boolean isPasswordInputType(int t) {
        int cls = t & InputType.TYPE_MASK_CLASS;
        int var = t & InputType.TYPE_MASK_VARIATION;
        if (cls == InputType.TYPE_CLASS_TEXT) {
            return var == InputType.TYPE_TEXT_VARIATION_PASSWORD
                    || var == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
                    || var == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD;
        }
        if (cls == InputType.TYPE_CLASS_NUMBER) {
            return var == InputType.TYPE_NUMBER_VARIATION_PASSWORD;
        }
        return false;
    }

    /** Whether n takes a long press. A list that watches the touches itself says so only in the actions of its rows. */
    static boolean longClickable(AccessibilityNodeInfo n) {
        return n.isLongClickable() || n.getActionList().contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_LONG_CLICK);
    }

    /** Hint text is a placeholder, never content. */
    static boolean showsHint(AccessibilityNodeInfo n, String raw) {
        if (n.isShowingHintText()) return true;
        if (!n.isEditable() || raw.isEmpty()) return false;
        // A cursor behind a character stands in real text, which may equal the hint (a quantity of 0).
        return n.getTextSelectionEnd() <= 0 && raw.equals(str(n.getHintText()));
    }

    /** The text a node really holds: empty while it shows its hint. Do not use on password nodes. */
    static String realText(AccessibilityNodeInfo n) {
        CharSequence cs = n.getText();
        String raw = cs == null ? "" : cs.toString();
        return raw.isEmpty() || isLabel(n, raw) ? numberState(n) : showsHint(n, raw.trim()) ? "" : raw;
    }

    private static final Pattern NUMBER = Pattern.compile("[-+]?[0-9.,]*[0-9]([eE][-+]?[0-9]+)?");

    /** What a number field of a web page holds: the browser says it as the state of a field without text. Or "". */
    static String numberState(AccessibilityNodeInfo n) {
        if (Build.VERSION.SDK_INT < 30 || !n.isEditable() || isPasswordNode(n) || !TouchPoint.ofChrome(n)) return "";
        String state = str(n.getStateDescription());
        return NUMBER.matcher(state).matches() ? state : "";
    }

    /** Whether raw is the label of an empty number field of a web page, which the browser gives for its text. */
    private static boolean isLabel(AccessibilityNodeInfo n, String raw) {
        return !raw.isEmpty() && n.isEditable() && (n.getInputType() & InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_NUMBER
                && !isPasswordNode(n) && TouchPoint.ofChrome(n) && !NUMBER.matcher(raw.trim()).matches();
    }

    /** One accessibility node, described once so the tree, selectors and fingerprints agree. */
    static final class N {
        AccessibilityNodeInfo node;
        final List<N> kids = new ArrayList<>(2);
        final Rect b = new Rect();
        String text = "";
        String desc = "";
        /** Android may have left out the end of the text or description. */
        boolean textCut, descCut;
        String hint = "";
        String cls = "";
        String resId = "";
        boolean clickable, longClickable, editable, scrollable, checkable, checked;
        /** Neither checked nor unchecked: some of what is under it is. Its state says so. */
        boolean partiallyChecked;
        boolean focused, selected, enabled, password, hasValue;
        /** See {@link Visibility#isOffscreen}: it can be clicked by its id, and b is no place to touch. */
        boolean offscreen;
        /** What a scrolling area of a web page leaves of it, too little for a line of its own; only in a tree. */
        boolean sliver;
        /** The innermost such area around it, or null; only in a tree. */
        Rect area;
        /** Folded into a clickable ancestor's line. */
        boolean consumed;
        /** Survives into the tree as a line of its own. */
        boolean keep;
        /** Has no words, though it takes up much of the window: see {@link #markPicture}. */
        boolean picture;
        /** A large part of a web page with nothing in it to read: see {@link #markUnread}. */
        boolean unread;
        /** It can be scrolled on, down to what the tree does not hold; see {@link #markMoreBelow}. */
        boolean moreBelow;
        /** Is or is in a web page; and of a page or a list in it what the tree leaves out. */
        boolean inPage;
        WebScroll.Rest rest;
        /** Its text was left out: it belongs to a protected app's notification. */
        boolean hidden;
        /** Its state, value and error, or null. */
        ControlInfo info;
        List<String> merged;
        int order;
        /**
         * The list row the node is in, or the node itself when it is a control without a text of
         * its own; null when there is nothing to know it by. A list shows other content in the same
         * views as it scrolls: "More options" stays "More options", but now belongs to another row.
         */
        Row row;
        /** How many levels up that row is; 0 is the node itself. */
        int rowUp;

        boolean interactive() {
            return clickable || longClickable || editable || scrollable || checkable;
        }

        boolean labeled() {
            return !text.isEmpty() || !desc.isEmpty() || !hint.isEmpty() || merged != null
                    || ControlInfo.reports(this);
        }
    }

    static N describe(AccessibilityNodeInfo node) {
        N n = new N();
        n.node = node;
        node.getBoundsInScreen(n.b);
        n.cls = shortClass(node.getClassName());
        n.resId = shortResId(node.getViewIdResourceName());
        n.clickable = node.isClickable();
        n.longClickable = longClickable(node);
        n.editable = node.isEditable();
        n.scrollable = node.isScrollable();
        n.checkable = node.isCheckable();
        n.checked = node.isChecked();
        n.partiallyChecked = n.checkable && NodeFields.partiallyChecked(node);
        n.focused = node.isFocused();
        n.selected = node.isSelected();
        n.enabled = node.isEnabled();
        n.password = isPasswordNode(node);
        n.offscreen = Visibility.isOffscreen(node);

        String raw = str(node.getText());
        String hint = str(node.getHintText());
        if (isLabel(node, raw)) {
            if (hint.isEmpty()) hint = raw;
            raw = "";
        }
        String number = raw.isEmpty() ? numberState(node) : "";
        if (!number.isEmpty()) raw = number;
        if (number.isEmpty() && showsHint(node, raw)) {
            n.hint = hint.isEmpty() ? raw : hint;
            raw = "";
        } else if (raw.isEmpty() || n.editable || NodeFields.isDropDown(node)) {
            n.hint = hint;
        }
        if (n.password) {
            // Never read a password back, not even its length.
            n.hasValue = !raw.isEmpty();
            raw = "";
        }
        String desc = str(node.getContentDescription());
        // In a filled field the hint says which one it is, unless another label says so. A password is
        // not compared with it: a hint that is missing would tell what was typed.
        if (!raw.isEmpty() && (hint.equals(raw) || hint.equals(desc))) n.hint = "";
        n.textCut = !raw.isEmpty() && number.isEmpty() && LongText.mayBeCut(node.getText());
        n.descCut = !desc.isEmpty() && LongText.mayBeCut(node.getContentDescription());
        if (raw.isEmpty() && desc.isEmpty()) raw = NodeFields.name(node);
        ControlInfo info = ControlInfo.read(node, n.password);
        if (PhoneAccessibilityService.isProtectedText(node, raw)
                || PhoneAccessibilityService.isProtectedText(node, desc)
                || PhoneAccessibilityService.isProtectedText(node, n.hint)
                || (info != null && (PhoneAccessibilityService.isProtectedText(node, info.state)
                        || PhoneAccessibilityService.isProtectedText(node, info.error)))) {
            // One field gives the row away as a protected app's: none of it is read.
            n.hidden = true;
            n.hint = "";
            n.textCut = n.descCut = false;
            return n;
        }
        n.text = PhoneAccessibilityService.ownSafe(node, raw);
        n.hint = PhoneAccessibilityService.ownSafe(node, n.hint);
        n.desc = PhoneAccessibilityService.ownSafe(node, desc);
        if (info != null) {
            info.state = PhoneAccessibilityService.ownSafe(node, info.state);
            info.error = PhoneAccessibilityService.ownSafe(node, info.error);
            n.info = info;
        }
        return n;
    }

    // ---------------------------------------------------------------- which nodes become lines

    /**
     * Breadth-first, so a visit cap thins every subtree instead of dropping the last ones.
     * A node that is not visible but may hold visible ones ({@link Visibility#opens}) keeps its
     * place as an empty N: without a size or a label it never becomes a line, and what is in it
     * stays where it is on screen. What a list of a web page hides is looked into last.
     *
     * @param deadline the uptime at which it ends
     * @param truncated gets whether something was left out, and whether that was because the time ran out
     */
    static N buildTree(AccessibilityNodeInfo root, long deadline, boolean[] truncated, int[] hidden) {
        N top = describe(root);
        ArrayDeque<Object[]> queue = new ArrayDeque<>(), later = new ArrayDeque<>();
        queue.add(new Object[] {top, 0, null, null});
        int visited = 1;
        int opened = 0;
        NodeBlocks nodes = new NodeBlocks(root);
        Visibility.Looks looks = Visibility.looks();
        while (!queue.isEmpty() || !later.isEmpty()) {
            Object[] item = queue.isEmpty() ? later.poll() : queue.poll();
            N n = (N) item[0], page = (N) item[3];
            int depth = (Integer) item[1];
            int cc = n.node.getChildCount();
            if (cc == 0) continue;
            if (depth >= MAX_DEPTH) {
                truncated[0] = true;
                continue;
            }
            for (int i = 0; i < cc; i++) {
                if (visited >= PhoneAccessibilityService.MAX_VISIT) {
                    truncated[0] = true;
                    return top;
                }
                if (SystemClock.uptimeMillis() > deadline) {
                    truncated[0] = truncated[1] = true;
                    return top;
                }
                AccessibilityNodeInfo c = nodes.child(n.node, i);
                if (c == null) continue;
                boolean visible = c.isVisibleToUser();
                if (!visible && !Visibility.opens(n.node, i, c, looks)) {
                    if (page != null) page.rest.add(c);
                    continue;
                }
                boolean seen = visible && !Visibility.isOffscreen(c);
                if (seen) {
                    visited++;
                } else if (++opened > PhoneAccessibilityService.MAX_VISIT) {
                    // Counted apart, so that these never take the place of visible nodes.
                    truncated[0] = true;
                    continue;
                }
                if (PhoneAccessibilityService.isProtectedNode(c)) {
                    // The count is of Sensitive App Guard's doing only.
                    if (visible && !PhoneAccessibilityService.isOwnerOnlyNode(c)) hidden[0]++;
                    continue;
                }
                N k = visible ? describe(c) : new N();
                k.node = c;
                if (k.hidden) hidden[0]++;
                n.kids.add(k);
                k.area = (Rect) item[2];
                boolean large = isLarge(k.b);
                Rect inner = Visibility.clip(c, k.b, k.area);
                k.sliver = large && !isLarge(k.b);
                boolean whole = k.cls.equals("WebView");
                k.inPage = whole || page != null;
                boolean own = whole || k.inPage && k.scrollable && !isSideways(c);
                if (own) k.rest = new WebScroll.Rest(k.b);
                (seen || !visible ? queue : later).add(new Object[] {k, depth + 1, inner, own ? k : page});
            }
        }
        return top;
    }

    /** A row is looked for this many levels up, and read to this many nodes. */
    private static final int ROW_UP = 12;
    private static final int ROW_NODES = 60;
    /** A list with more than that is not searched for what a row has in common with the others. */
    private static final int ROW_SIBLINGS = 500;
    /** What holds more labels than this and fills its list is a page, not a row: any of them can change on its own. */
    private static final int ROW_LABELS = 10;

    /** What a row of a list says: tells whether its views still show the same row. */
    static final class Row {
        private final AccessibilityNodeInfo top;
        private final Rect bounds = new Rect();
        /**
         * The first label with a letter in it that no other row of the list says, else the first one;
         * one of a button only if there is no other. Null if there is none.
         */
        String name;
        /** The view that says the name. */
        private AccessibilityNodeInfo named;
        final List<String> labels = new ArrayList<>();
        /** The labels that are no button's, and the views that say them. */
        private final List<String> texts = new ArrayList<>();
        private final List<AccessibilityNodeInfo> sayers = new ArrayList<>();
        /** Other rows say each of its texts as well: only all of them together tell it. */
        private boolean shared;
        /** It takes up all of its list, or is in none. */
        private boolean fillsList = true;
        /** There was more in it than was read. */
        private boolean partial;
        /** Reads the other rows of its list and names it among them; null once done, see {@link Rows}. */
        private Runnable among;
        /** Its number in the list or, where the list does not tell, its place on the screen. */
        private final Object place;

        Row(AccessibilityNodeInfo top) {
            this.top = top;
            AccessibilityNodeInfo.CollectionItemInfo item = top.getCollectionItemInfo();
            top.getBoundsInScreen(bounds);
            place = item == null ? bounds : Arrays.asList(item.getRowIndex(), item.getColumnIndex());
        }

        private void nameIt(N n) {
            name = ownLabel(n);
            named = n.node;
        }

        /** @param said how many rows of its list say a label */
        private void nameAmong(Map<String, Integer> said, Rect list) {
            fillsList = bounds.width() * 10L >= list.width() * 9L && bounds.height() * 10L >= list.height() * 9L;
            for (int i = 0; i < texts.size(); i++) {
                if (!hasLetter(texts.get(i))) continue;
                shared = said.get(texts.get(i)) > 1;
                if (shared) continue;
                name = texts.get(i);
                named = sayers.get(i);
                return;
            }
        }

        /** To call before the row is kept to tell later whether its views show another one. */
        void nameAmongOthers() {
            Runnable todo = among;
            among = null;
            if (todo != null) todo.run();
        }

        /** Whether it can be told from other rows: not without a name, nor when it is a page. */
        boolean isKnown() {
            return name != null && (labels.size() <= ROW_LABELS || !fillsList);
        }

        /** Whether now, read from the same views later, is still this row. */
        boolean isStill(Row now) {
            if (now == null || shared && !now.partial && !now.labels.containsAll(inWords(texts))) return false;
            if (now.labels.contains(name)) return true;
            // Of a long row not all is read. The view that gave it its name can still tell.
            String said = now.partial ? nameNow() : now.sayingLike(name);
            if (name.equals(said)) return true;
            // The name can be a countdown. Then the row is the same if all it says in words is what it said
            // before, and something of that is in no other row: order 1001 and 1002 differ in more than that.
            if (said == null || !withoutNumbers(name).equals(withoutNumbers(said)) || !place.equals(now.place)) return false;
            List<String> same = inWords(texts);
            if (!now.labels.containsAll(same)) return false;
            // Only a number and buttons: a counter.
            if (same.isEmpty()) same = inWords(labels);
            same.retainAll(now.labels);
            return !same.isEmpty() && !now.othersSay(same);
        }

        /** What it says in the words of s, whatever the numbers, else its name. */
        private String sayingLike(String s) {
            for (String t : texts) if (withoutNumbers(t).equals(withoutNumbers(s))) return t;
            return name;
        }

        private String nameNow() {
            // A copy: the same object can be another entry's node, and in use.
            AccessibilityNodeInfo n = AccessibilityNodeInfo.obtain(named);
            return Ask.refresh(n) ? ownLabel(describe(n)) : null;
        }

        /** Those with a letter in them ("1." is in many rows), without the name. */
        private List<String> inWords(List<String> all) {
            List<String> out = new ArrayList<>();
            for (String s : all) if (!s.equals(name) && hasLetter(s)) out.add(s);
            return out;
        }

        /** Whether the other rows on the screen say all of that too. */
        private boolean othersSay(List<String> all) {
            AccessibilityNodeInfo list = Ask.parent(top);
            int count = list == null ? 0 : list.getChildCount();
            if (count > ROW_SIBLINGS) return true;
            List<String> left = new ArrayList<>(all);
            for (int i = 0; i < count && !left.isEmpty(); i++) {
                AccessibilityNodeInfo c = Ask.child(list, i);
                if (c == null || c.equals(top) || !c.isVisibleToUser() || PhoneAccessibilityService.isProtectedNode(c)) continue;
                left.removeAll(readRow(describe(c), true).labels);
            }
            return left.isEmpty();
        }

        private static boolean hasLetter(String s) {
            return s.codePoints().anyMatch(Character::isLetter);
        }

        private static String withoutNumbers(String s) {
            return s.replaceAll("\\p{Nd}+", "0");
        }
    }

    private static boolean isList(AccessibilityNodeInfo n) {
        return n != null && n.getCollectionInfo() != null;
    }

    /** What the user types is no label: it changes without the row becoming another one. */
    private static String ownLabel(N n) {
        if (n.editable || n.password) return "";
        return !n.text.isEmpty() ? n.text : n.desc;
    }

    /** @param live n came without its children, which are then read from the screen */
    private static Row readRow(N n, boolean live) {
        Row row = new Row(n.node);
        N button = null;
        ArrayDeque<N> stack = new ArrayDeque<>();
        // What is scrolled off comes last: a tree names a row by what is visible.
        ArrayDeque<AccessibilityNodeInfo> off = new ArrayDeque<>();
        stack.push(n);
        for (int visited = 0; visited < ROW_NODES && !(stack.isEmpty() && off.isEmpty()); visited++) {
            N k = stack.isEmpty() ? describe(off.poll()) : stack.pop();
            String label = ownLabel(k);
            if (!label.isEmpty()) {
                row.labels.add(label);
                boolean named = Row.hasLetter(label);
                if (k != n && k.interactive()) {
                    if (named && button == null) button = k;
                } else {
                    row.texts.add(label);
                    row.sayers.add(k.node);
                    if (named && row.name == null) row.nameIt(k);
                }
            }
            if (k.scrollable || isList(k.node)) continue; // what is in it moves on its own
            List<N> kids = live ? new ArrayList<>() : k.kids;
            for (int i = 0; live && i < k.node.getChildCount(); i++) {
                AccessibilityNodeInfo c = Ask.child(k.node, i);
                if (c == null || PhoneAccessibilityService.isProtectedNode(c)) continue;
                if (c.isVisibleToUser()) kids.add(describe(c));
                else if (off.size() < ROW_NODES) off.add(c);
            }
            for (int i = kids.size() - 1; i >= 0; i--) stack.push(kids.get(i));
        }
        row.partial = !(stack.isEmpty() && off.isEmpty());
        if (row.name == null && button != null) row.nameIt(button);
        return row;
    }

    /** Names the rows of a list, or those of them on screen, by what tells them apart: not by a status many share. */
    private static void nameRows(Collection<Row> rows, Rect list) {
        Map<String, Integer> said = new HashMap<>();
        for (Row row : rows) for (String s : new HashSet<>(row.labels)) said.merge(s, 1, Integer::sum);
        for (Row row : rows) row.nameAmong(said, list);
    }

    /**
     * The rows of the lists that the nodes of one answer are in, each read
     * once. The other rows of a list are read only when a row is kept
     * ({@link Row#nameAmongOthers}): a node that has its id from the tree is
     * compared with the row kept then, which needs no name of its own.
     */
    static final class Rows {
        private final Map<AccessibilityNodeInfo, Map<AccessibilityNodeInfo, Row>> lists = new HashMap<>();
        private final Set<AccessibilityNodeInfo> named = new HashSet<>();

        private Row of(AccessibilityNodeInfo list, AccessibilityNodeInfo top) {
            Map<AccessibilityNodeInfo, Row> rows = lists.get(list);
            if (rows == null) lists.put(list, rows = new HashMap<>());
            Row row = rows.get(top);
            if (row == null) {
                Rect b = new Rect();
                list.getBoundsInScreen(b);
                row = readRow(describe(top), true);
                nameRows(Collections.singletonList(row), b);
                row.among = () -> nameAll(list);
                rows.put(top, row);
            }
            return row;
        }

        private void nameAll(AccessibilityNodeInfo list) {
            if (!named.add(list)) return;
            Map<AccessibilityNodeInfo, Row> rows = lists.get(list);
            List<Row> on = new ArrayList<>();
            int count = list.getChildCount();
            Visibility.Looks looks = Visibility.looks();
            for (int i = 0; count <= ROW_SIBLINGS && i < count; i++) {
                AccessibilityNodeInfo c = Ask.child(list, i);
                if (c == null || PhoneAccessibilityService.isProtectedNode(c)) continue;
                if (!c.isVisibleToUser() && !Visibility.opens(list, i, c, looks)) continue;
                Row row = rows.get(c);
                if (row == null) rows.put(c, row = readRow(describe(c), true));
                row.among = null;
                on.add(row);
            }
            Rect b = new Rect();
            list.getBoundsInScreen(b);
            nameRows(on, b);
        }
    }

    /** Sets {@link N#row} of n, which is in that row of a list (or in none, null) so many levels below its top. */
    private static void setRow(N n, Row row, int up, boolean live) {
        if (n.scrollable || isList(n.node)) return; // stays the same list whatever it shows
        if (row != null && row.isKnown() && up <= ROW_UP) {
            n.row = row;
            n.rowUp = up;
        } else if (n.interactive() && !n.editable && ownLabel(n).isEmpty()) {
            Row own = readRow(n, live);
            if (own.isKnown()) n.row = own;
        }
    }

    /** {@link #setRow} for the whole tree. */
    private static void markRows(N n, Row row, int up) {
        setRow(n, row, up, false);
        List<Row> rows = new ArrayList<>();
        if (isList(n.node)) {
            for (N k : n.kids) rows.add(readRow(k, false));
            nameRows(rows, n.b);
        }
        for (int i = 0; i < n.kids.size(); i++) {
            if (rows.isEmpty()) markRows(n.kids.get(i), row, up + 1);
            else markRows(n.kids.get(i), rows.get(i), 0);
        }
    }

    /** {@link #describe} with {@link N#row} as {@link #lines} sets it. */
    static N describeInRow(AccessibilityNodeInfo node, Rows rows) {
        N n = describe(node);
        AccessibilityNodeInfo at = node;
        for (int up = 0; up <= ROW_UP; up++) {
            AccessibilityNodeInfo parent = Ask.parent(at);
            if (parent == null) break;
            if (isList(parent)) {
                setRow(n, rows.of(parent, at), up, true);
                return n;
            }
            at = parent;
        }
        setRow(n, null, 0, true);
        return n;
    }

    /** The row that many levels above node as it is now, or null. */
    static Row rowNow(AccessibilityNodeInfo node, int up) {
        AccessibilityNodeInfo row = node;
        for (; up > 0 && row != null; up--) row = Ask.parent(row);
        return row == null ? null : readRow(describe(row), true);
    }

    static boolean collectLabels(N n, List<N> out, int max) {
        for (N k : n.kids) {
            if (k.interactive()) continue; // keeps its own line
            if (!k.text.isEmpty() || !k.desc.isEmpty()) {
                out.add(k);
                if (out.size() > max) return false;
            }
            if (!collectLabels(k, out, max)) return false;
        }
        return true;
    }

    /**
     * Whether n holds a text field and more than one other control, as the root of a web app does, which listens to all
     * clicks: whoever reads what it says has to see where each word stands.
     */
    private static boolean isForm(N n) {
        int[] found = new int[2];
        countControls(n, found);
        return found[0] > 0 && found[1] > 1;
    }

    private static void countControls(N n, int[] found) {
        for (N k : n.kids) {
            if (k.editable) found[0]++;
            else if (k.interactive() && k.labeled() || k.checkable) found[1]++;
            countControls(k, found);
        }
    }

    /**
     * Folds the labels under a clickable row into that row, so "Wi-Fi" and its
     * summary do not show up as extra lines an agent might try to click.
     */
    static void mergeLabels(N n) {
        if (n.clickable && !n.scrollable && !n.editable && !n.kids.isEmpty()) {
            List<N> labels = new ArrayList<>();
            // A clickable container with many labels is a screen, not a row.
            if (collectLabels(n, labels, 6) && !labels.isEmpty() && !isForm(n)) {
                List<String> pieces = new ArrayList<>();
                for (N l : labels) {
                    // A value or an error is not in the row's text, so what has one keeps its line.
                    l.consumed = !ControlInfo.reports(l);
                    String piece = !l.text.isEmpty() ? l.text : l.desc;
                    if (piece.equalsIgnoreCase(n.text) || piece.equalsIgnoreCase(n.desc)) continue;
                    if (!pieces.contains(piece)) pieces.add(piece);
                }
                if (!pieces.isEmpty()) n.merged = pieces;
            }
        }
        for (N k : n.kids) mergeLabels(k);
    }

    /**
     * Decides which nodes become lines. A clickable wrapper with no label and no
     * id adds nothing once something inside it is listed; web content (Gecko
     * marks every element clickable) is mostly such wrappers.
     *
     * @return whether n or anything below it is kept
     */
    static boolean selectLines(N n, boolean onlyInteractive) {
        boolean below = false;
        for (N k : n.kids) below |= selectLines(k, onlyInteractive);
        boolean self = !n.consumed && (isLarge(n.b) || n.sliver && n.labeled())
                && (!onlyInteractive || n.interactive() || n.labeled());
        if (self && onlyInteractive && below && !n.labeled() && n.resId.isEmpty()
                && !n.editable && !n.scrollable && !n.checkable && !n.focused) {
            self = false;
        }
        n.keep = self;
        return self || below;
    }

    private static boolean isLarge(Rect b) {
        return b.width() >= MIN_SIDE && b.height() >= MIN_SIDE;
    }

    /**
     * The row at the edge of a list of a web page is there though nothing of it can be touched, like the ones behind it.
     * Another line of the list that says the same is enough.
     */
    private static void markSlivers(List<N> flat) {
        for (N n : flat) {
            if (!n.sliver || !n.keep) continue;
            n.offscreen = true;
            for (N o : flat) if (o != n && o.keep && o.area == n.area && label(o).equals(label(n)) && o.desc.equals(n.desc)) n.keep = false;
        }
    }

    static void flatten(N n, List<N> out) {
        n.order = out.size();
        out.add(n);
        for (N k : n.kids) flatten(k, out);
    }

    /**
     * Keeps the largest view that only a picture can show, when it is larger than a sixth of the window: a canvas, a
     * map, a game. Nothing else in the tree tells that there is more than the lines around it. An ImageView can be a
     * decoration or a background, and a plain view that an app draws itself, such as the month of a calendar, looks like
     * an empty one: they have to fill half of the window and be free of words, and the plain view be there for touches.
     *
     * @param page the window shows a web page with something in it: then what a browser draws the page on is no picture.
     *             An app can have a map or a camera under a page of its own that is clear in most places
     */
    private static void markPicture(N top, List<N> flat, boolean page, Predicate<String> browser) {
        long half = area(top.b) / 2, most = half / 3;
        N picture = null;
        for (N n : flat) {
            if (area(n.b) <= most || n.labeled() || n.offscreen || n.hidden) continue;
            // What a canvas holds is for browsers that cannot show it.
            boolean drawn = isDrawn(n.cls);
            if (page && !n.inPage && drawn && flat.stream().anyMatch(o -> o.cls.equals("WebView") && n.b.contains(o.b) && area(o.b) * 2 >= area(n.b))
                    && top.node != null && browser.test(String.valueOf(top.node.getPackageName()))) continue;
            if (!drawn && (holdsLine(n) || !(n.cls.equals("ImageView") || n.cls.equals("View") && n.clickable && !TouchPoint.ofChrome(n.node)))) continue;
            if (!drawn && area(n.b) <= half) continue;
            if (!drawn && flat.stream().anyMatch(o -> o.labeled() && Rect.intersects(o.b, n.b))) continue;
            most = area(n.b);
            picture = n;
        }
        if (picture != null) picture.keep = picture.picture = true;
    }

    /** Whether only a picture shows what a view of this class holds. */
    static boolean isDrawn(String cls) {
        return cls.equals("Image") || cls.endsWith("SurfaceView") || cls.endsWith("TextureView") || cls.equals("VideoView");
    }

    /** Whether this part of a web page, in view there, is as large as several lines of text. */
    static boolean isLargePart(Rect b, Rect view) {
        return b.intersect(view) && b.width() * 2 >= view.width() && b.height() * 8 >= view.height();
    }

    /**
     * Keeps the large parts of a web page that have nothing in them, unless something else says what is there. A browser at
     * times leaves the text of such a part out of what it tells, and the lines around it look complete.
     */
    private static void markUnread(N top, List<N> flat) {
        int left = 3;
        for (N n : flat) {
            if (left == 0 || !n.cls.equals("View") || !n.kids.isEmpty() || n.labeled() || n.offscreen || n.hidden || n.node == null
                    || !TouchPoint.ofChrome(n.node) || n.node.getChildCount() > 0 || !isLargePart(new Rect(n.b), top.b)) continue;
            List<Rect> on = new ArrayList<>();
            for (N o : flat) {
                if (o != n && !o.offscreen && (o.unread || o.kids.isEmpty() && (o.labeled() || isDrawn(o.cls) && o.inPage)) && Rect.intersects(o.b, n.b)) on.add(o.b);
            }
            // A bar of the page can lie over its upper or lower end. What is further in says what is there.
            Rect free = new Rect(n.b);
            int near = top.b.height() / 16, bar = top.b.height() / 8;
            on.sort((a, b) -> Integer.compare(a.top, b.top));
            for (Rect o : on) if (o.top <= free.top + near && o.bottom <= n.b.top + bar) free.top = Math.max(free.top, o.bottom);
            on.sort((a, b) -> Integer.compare(b.bottom, a.bottom));
            for (Rect o : on) if (o.bottom >= free.bottom - near && o.top >= n.b.bottom - bar) free.bottom = Math.min(free.bottom, o.top);
            if (!isLargePart(new Rect(free), top.b) || on.stream().anyMatch(o -> Rect.intersects(o, free))) continue;
            n.keep = n.unread = true;
            left--;
        }
    }

    /**
     * Says of the largest areas that go on below that they do: nobody scrolls to what he does not know of. An app's list
     * offers to scroll on only while it can. A web page may offer that at its end as well, so what was seen of it counts;
     * Firefox does not say where that is.
     */
    private static void markMoreBelow(List<N> flat) {
        List<N> more = new ArrayList<>();
        for (N n : flat) {
            if (!n.keep || !n.scrollable || n.offscreen) continue;
            if (n.inPage ? n.rest != null && TouchPoint.ofChrome(n.node) && n.rest.goesOn(n.node) : offersMoreBelow(n)) more.add(n);
        }
        Collections.sort(more, (a, b) -> Long.compare(area(b.b), area(a.b)));
        for (N n : more.subList(0, Math.min(3, more.size()))) n.moreBelow = true;
    }

    /** Pagers of home screens call themselves a ScrollView and offer to go forward: only what is surely meant as down counts. */
    private static boolean offersMoreBelow(N n) {
        if (PhoneAccessibilityService.hasAction(n.node, android.R.id.accessibilityActionScrollDown)) return true;
        AccessibilityNodeInfo.CollectionInfo c = n.node.getCollectionInfo();
        return c != null && (c.getRowCount() > c.getColumnCount() || c.getRowCount() < 0 && c.getColumnCount() == 1)
                && PhoneAccessibilityService.hasAction(n.node, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
    }

    static boolean isSideways(AccessibilityNodeInfo n) {
        boolean across = false;
        for (AccessibilityNodeInfo.AccessibilityAction a : n.getActionList()) {
            int id = a.getId();
            if (id == android.R.id.accessibilityActionScrollUp || id == android.R.id.accessibilityActionScrollDown) return false;
            across |= id == android.R.id.accessibilityActionScrollLeft || id == android.R.id.accessibilityActionScrollRight;
        }
        return across;
    }

    private static boolean holdsLine(N n) {
        for (N k : n.kids) if (k.keep || holdsLine(k)) return true;
        return false;
    }

    private static long area(Rect r) {
        return (long) r.width() * r.height();
    }

    /** How many numbers {@link #lines} says about how it looks. */
    static final int LOOKS = 9;

    /**
     * The nodes of root's window that become lines of the tree, in the order they are on screen.
     *
     * @param look gets what {@link #look} says of all nodes, or 0 when not all of them were read; and then which of them is
     *         the field with the focus, or 0; and then 1 for a web page that shows nothing yet, or 0; and then 1 for
     *         one that shows something, or 0; and then the first of these for what is in web pages alone, or 0 without any; and then 1 for a
     *         progress bar outside of them, 2 for a button that stops the loading, 3 for both, or 0; and then how many other
     *         nodes outside of them have a label; and then which document the web page is and what it is called, or 0 without a title;
     *         and then how many of the nodes that number 6 counts are no control and in none, as the words of a message
     * @param browser whether the app with this package name is a browser
     */
    static List<N> lines(AccessibilityNodeInfo root, boolean onlyInteractive, boolean[] truncated, int[] hidden, long[] look,
            Predicate<String> browser) {
        N top = buildTree(root, SystemClock.uptimeMillis() + PhoneAccessibilityService.CAPTURE_BUDGET_MS, truncated, hidden);
        markRows(top, null, 0);
        mergeLabels(top);
        selectLines(top, onlyInteractive);
        List<N> flat = new ArrayList<>();
        flatten(top, flat);
        markSlivers(flat);
        int count = 0, inPages = 0;
        for (N n : flat) {
            count++;
            if (n.inPage && !isSilent(n)) inPages++;
            // A loading bar that comes up before the page, or at its top, does not make it another field.
            if (n.editable && n.focused) look[1] = n.inPage ? -inPages : count;
        }
        if (holdsMore(top, false)) look[3] = 1;
        else if (!truncated[0] && hidden[0] == 0 && isBlankPage(flat)) look[2] = 1;
        markPicture(top, flat, look[3] == 1, browser);
        if (look[3] == 1 && !truncated[0]) markUnread(top, flat);
        if (!truncated[0] && hidden[0] == 0) {
            look[0] = look(flat, false);
            if (inPages > 0) look[4] = look(flat, true);
            boolean stop = false, address = false;
            for (N n : flat) {
                if (n.inPage) continue;
                if (n.cls.equals("ProgressBar")) look[5] |= 1;
                else if (n.labeled() && !n.consumed) look[6]++;
                stop |= n.resId.equals(STOP_LOADING);
                address |= n.focused && n.resId.equals(ADDRESS);
            }
            // Beside an address that is being typed the same button empties the field.
            if (stop && !address) look[5] |= 2;
            look[7] = document(flat);
            look[8] = words(top);
        }
        // With the time over, nobody knows what was not looked at.
        if (!truncated[1]) markMoreBelow(flat);

        List<N> kept = new ArrayList<>();
        for (N n : flat) {
            if (n.keep) kept.add(n);
        }
        return kept;
    }

    /** What Samsung Internet's bar says of the connection is a button, but while a page loads a picture in the address. */
    private static int words(N n) {
        if (n.inPage || n.clickable || n.editable) return 0;
        int count = n.labeled() && !n.cls.equals("ProgressBar") ? 1 : 0;
        for (N k : n.kids) count += words(k);
        return count;
    }

    /** Samsung Internet has them in its bar. Its progress bar is there only once the old page is gone. */
    private static final String STOP_LOADING = "toolbar_delete_url", ADDRESS = "location_bar_edit_text";

    /** The first web page in the tree that has a title, by itself and by that. The view around it stays when the page is another one. */
    private static long document(List<N> flat) {
        for (N n : flat) {
            if (n.cls.equals("WebView") && n.node != null && n.labeled()) return document(n);
        }
        return 0;
    }

    private static long document(N page) {
        return mix(0xcbf29ce484222325L, page.node.hashCode(), page.text.hashCode(), page.desc.hashCode());
    }

    /** A browser has fewer nodes in its bars. */
    private static final int BAR_NODES = 300;

    /**
     * The numbers 5 and 7 of {@link #lines} without a look into the page, for the moment right before or after an input.
     *
     * @param root of a browser, or null
     */
    static long[] loading(AccessibilityNodeInfo root) {
        long[] is = {0, 0};
        boolean stop = false, address = false;
        ArrayDeque<AccessibilityNodeInfo> left = new ArrayDeque<>();
        if (root != null) left.add(root);
        for (int i = 0; i < BAR_NODES && !left.isEmpty(); i++) {
            AccessibilityNodeInfo n = left.poll();
            String cls = shortClass(n.getClassName()), id = shortResId(n.getViewIdResourceName());
            if (cls.equals("WebView")) {
                N page = describe(n);
                page.node = n;
                if (page.labeled()) {
                    if (is[1] == 0) is[1] = document(page);
                    continue;
                }
            }
            if (cls.equals("ProgressBar")) is[0] |= 1;
            stop |= id.equals(STOP_LOADING);
            address |= n.isFocused() && id.equals(ADDRESS);
            for (int k = 0; k < n.getChildCount(); k++) {
                AccessibilityNodeInfo c = Ask.child(n, k);
                if (c != null && c.isVisibleToUser() && !PhoneAccessibilityService.isProtectedNode(c)) left.add(c);
            }
        }
        if (stop && !address) is[0] |= 2;
        return is;
    }

    /** Whether most of the window is a web page with nothing in it, as a browser has it until it has read the page. */
    private static boolean isBlankPage(List<N> flat) {
        boolean page = false;
        for (N n : flat) {
            if (n.cls.equals("WebView")) page |= area(n.b) * 2 >= area(flat.get(0).b);
            else if (n.node != null && TouchPoint.ofChrome(n.node)) return false;
        }
        return page;
    }

    /** Whether a web page holds anything but pages: Firefox and older engines do not mark what they made. */
    private static boolean holdsMore(N n, boolean inPage) {
        boolean page = n.cls.equals("WebView");
        if (inPage && !page) return true;
        for (N k : n.kids) if (holdsMore(k, inPage || page)) return true;
        return false;
    }

    /**
     * The words, states and places of the nodes in one number, which tells whether two trees show the same. The focus is
     * not among them: a control gets it from any touch, and a field loses it. Nor is what is silent in a web page
     * ({@link #isSilent}).
     */
    private static long look(List<N> nodes, boolean pageOnly) {
        long h = 0xcbf29ce484222325L;
        for (N n : nodes) {
            if (pageOnly && !n.inPage) continue;
            // Android's own backing of the navigation bar comes and goes with the focus of a field.
            if (n.resId.equals("navigationBarBackground") || n.resId.equals("statusBarBackground")) continue;
            if (n.inPage && isSilent(n)) continue;
            boolean[] is = {n.clickable, n.longClickable, n.editable, n.scrollable, n.checkable, n.checked, n.partiallyChecked,
                n.selected, n.enabled, n.password, n.hasValue, n.offscreen};
            int flags = 1;
            for (boolean b : is) flags = flags * 2 + (b ? 1 : 0);
            h = mix(h, flags, n.cls.hashCode(), n.resId.hashCode(), n.text.hashCode(), n.desc.hashCode(), n.hint.hashCode(),
                    n.b.left, n.b.top, n.b.right, n.b.bottom);
            ControlInfo c = n.info;
            if (c != null) {
                h = mix(h, c.state.hashCode(), Arrays.hashCode(c.states), c.error.hashCode(), Float.floatToIntBits(c.value),
                        Float.floatToIntBits(c.min), Float.floatToIntBits(c.max));
            }
        }
        return h;
    }

    /** A plain box or a text without a word, which no line tells of, such as the bar that some pages draw at their top while they load something. */
    private static boolean isSilent(N n) {
        return !n.unread && (n.cls.equals("View") || n.cls.equals("TextView")) && n.resId.isEmpty() && !n.labeled() && !n.interactive()
                && (n.info == null || n.info.state.isEmpty());
    }

    static long mix(long h, int... parts) {
        for (int part : parts) h = (h ^ part) * 0x100000001b3L;
        return h;
    }

    /** The rows under root whose labels {@link #lines} folds into one ({@link #label}); see {@link #buildTree}. None without a root. */
    static List<N> foldedRows(AccessibilityNodeInfo root, long deadline, boolean[] truncated) {
        List<N> rows = new ArrayList<>();
        if (root == null || PhoneAccessibilityService.isProtectedNode(root)) return rows;
        N top = buildTree(root, deadline, truncated, new int[1]);
        mergeLabels(top);
        flatten(top, rows);
        rows.removeIf(n -> n.merged == null || n.b.width() < MIN_SIDE || n.b.height() < MIN_SIDE);
        return rows;
    }

    /** What a tree says of node ({@link #label}) when all of it is folded from the labels in it; else empty. */
    static String foldedLabel(AccessibilityNodeInfo node, long deadline) {
        if (!node.isClickable() || node.isScrollable() || node.isEditable() || node.getChildCount() == 0) return "";
        boolean[] truncated = new boolean[2];
        List<N> rows = foldedRows(node, deadline, truncated);
        if (truncated[0]) return null;
        for (N n : rows) if (n.node.equals(node)) return n.text.isEmpty() ? label(n) : "";
        return "";
    }

    static int tier(N n, int screenH) {
        boolean actionable = n.clickable || n.longClickable || n.checkable;
        if (n.offscreen && !n.focused) return actionable || n.editable || n.scrollable ? 4 : 5;
        if (n.editable || n.focused) return 0;
        if (actionable && n.b.centerY() >= screenH * 3 / 4) return 1; // bottom bars: send, input, nav
        if (actionable || n.scrollable || n.picture || n.unread) return 2;
        return 3;
    }

    /**
     * Cuts the lines down to limit. What a list of a web page hides goes first,
     * then text-only nodes, so a long chat cannot push the message box and send
     * button out of the tree; what is left keeps its order on screen.
     */
    static List<N> trim(List<N> kept, int limit, final int screenH) {
        List<N> ranked = new ArrayList<>(kept);
        Collections.sort(ranked, (a, b) -> {
            int ta = tier(a, screenH);
            int tb = tier(b, screenH);
            return ta != tb ? Integer.compare(ta, tb) : Integer.compare(a.order, b.order);
        });
        Set<N> chosen = new HashSet<>(ranked.subList(0, limit));
        List<N> trimmed = new ArrayList<>(limit);
        for (N n : kept) if (chosen.contains(n)) trimmed.add(n);
        return trimmed;
    }

    // ---------------------------------------------------------------- how a line is written

    static String oneLine(String s, int max) {
        return clip(s, max).replace("\n", "\\n").replace("\r", "");
    }

    static String label(N n) {
        if (n.merged == null) return n.text;
        StringBuilder sb = new StringBuilder(n.text);
        for (String piece : n.merged) {
            if (sb.length() > 0) sb.append(Selector.LABEL_SEPARATOR);
            sb.append(piece);
        }
        return sb.toString();
    }

    /** [node_id] Class "text" desc="…" hint="…" state="…" value=50/0..200 error="…" #res_id flags [l,t,r,b], or offscreen for the last (N.picture) */
    static void appendLine(StringBuilder sb, int id, N n) {
        sb.append('[').append(id).append("] ").append(n.cls);
        String label = label(n);
        if (!label.isEmpty()) sb.append(" \"").append(oneLine(label, 200)).append('"');
        if (!n.desc.isEmpty() && !n.desc.equals(n.text)) {
            sb.append(" desc=\"").append(oneLine(n.desc, 120)).append('"');
        }
        if (!n.hint.isEmpty()) sb.append(" hint=\"").append(oneLine(n.hint, 80)).append('"');
        ControlInfo.append(sb, n);
        if (!n.resId.isEmpty()) sb.append(" #").append(n.resId);
        if (n.clickable) sb.append(" click");
        if (n.longClickable) sb.append(" long");
        if (n.editable) sb.append(" edit");
        if (n.scrollable) sb.append(n.moreBelow ? " scroll (more below)" : " scroll");
        if (n.checkable && !n.partiallyChecked) sb.append(n.checked ? " checked" : " unchecked");
        if (n.focused) sb.append(" focus");
        if (n.selected) sb.append(" selected");
        if (!n.enabled) sb.append(" disabled");
        if (n.password) sb.append(n.hasValue ? " password(filled)" : " password");
        if (n.offscreen) sb.append(" offscreen");
        else sb.append(" [").append(n.b.left).append(',').append(n.b.top).append(',')
                .append(n.b.right).append(',').append(n.b.bottom).append(']');
        if (n.picture) sb.append(" (a picture: phone_screenshot shows it)");
        else if (n.unread) sb.append(" (nothing to read in it: phone_screenshot shows what is there; if that is text, reload the page)");
    }

    static JSONObject nodeJson(int id, N n) throws Exception {
        JSONObject o = new JSONObject();
        o.put("node_id", id);
        o.put("class", n.cls);
        String label = label(n);
        if (!label.isEmpty()) o.put("text", clip(label, 300));
        if (label.length() > 300) o.put("text_length", label.length());
        if (!n.desc.isEmpty()) o.put("desc", clip(n.desc, 300));
        if (n.desc.length() > 300) o.put("desc_length", n.desc.length());
        if (!n.hint.isEmpty()) o.put("hint", clip(n.hint, 120));
        ControlInfo.putJson(o, n);
        if (!n.resId.isEmpty()) o.put("res_id", n.resId);
        if (n.clickable) o.put("clickable", true);
        if (n.longClickable) o.put("long_clickable", true);
        if (n.editable) o.put("editable", true);
        if (n.scrollable) o.put("scrollable", true);
        if (n.moreBelow) o.put("more_below", true);
        if (n.checkable && !n.partiallyChecked) o.put("checked", n.checked);
        if (n.focused) o.put("focused", true);
        if (n.selected) o.put("selected", true);
        o.put("enabled", n.enabled);
        if (n.password) o.put("password", true);
        putBounds(o, n.b, n.offscreen);
        return o;
    }

    static void putBounds(JSONObject o, Rect b, boolean offscreen) throws Exception {
        o.put("bounds", offscreen ? new JSONArray() : boundsJson(b));
        if (offscreen) o.put("offscreen", true);
    }
}
