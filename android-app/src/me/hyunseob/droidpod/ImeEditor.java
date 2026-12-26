package me.hyunseob.droidpod;

import android.accessibilityservice.InputMethod;
import android.os.SystemClock;
import android.text.InputType;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.SurroundingText;
import java.util.ArrayList;
import java.util.List;

/** One startInput, including restarts. Never reacquire a connection halfway through a write. */
final class ImeEditor {
    // Reject capped replies, including a long selection (not bounded by the before/after counts).
    private static final int DIRECT_LIMIT = 4096;
    private static final int NODE_LIMIT = 100000;
    /** How far to look on each side of the cursor of an editor that may not give all of its text. */
    private static final int LOOK_LIMIT = 50000;
    /**
     * SurroundingText's offset when the editor does not know where its text starts. The
     * platform answers it for every InputConnection that does not implement
     * getSurroundingText, Jetpack Compose fields among them.
     */
    private static final int UNKNOWN_OFFSET = -1;
    /**
     * A Compose field answers as if a step were done before the app has taken it over on
     * its next frame. Until then the answer proves nothing, and the next step can be lost:
     * a cursor moved right after Select all jumps back to the whole text, which the write
     * would then replace. Leave a few frames after every step.
     */
    static final int SETTLE_MS = 150;
    /** After this the text of a web page's editor and what Android shows of it have both had their time. */
    private static final int LATE_MS = 200;
    /** Android waits up to 2 s for an app that is busy. */
    private static final int SLOW_MS = 1000;

    interface Connection {
        SurroundingText read(int limit);
        void selectAll();
        void select(int start, int end);
        void commit(String text);
        void submit(int action);
        void sendKey(KeyEvent event);
        /** Whether the app takes input through this connection. Asks for no text, so a password field can be asked. */
        default boolean open() { return true; }
    }

    interface Check {
        void check() throws BridgeException;
    }

    /** {@code input} runs right before each step that reaches the app, and reads never call it. */
    static ImeEditor start(EditorInfo info, InputMethod.AccessibilityInputConnection ic, Check input) {
        if (info == null || ic == null) return null;
        return new ImeEditor(info, input, new Connection() {
            public SurroundingText read(int limit) { return Ask.editor(() -> ic.getSurroundingText(limit, limit, 0)); }
            public void selectAll() { ic.performContextMenuAction(android.R.id.selectAll); }
            public void select(int start, int end) { ic.setSelection(start, end); }
            public void commit(String text) { ic.commitText(text, 1, null); }
            public void submit(int action) { ic.performEditorAction(action); }
            public void sendKey(KeyEvent event) { ic.sendKeyEvent(event); }
            // This mode alone is on for every text, whatever it says, and off when nothing comes back.
            public boolean open() { return Ask.editor(() -> ic.getCursorCapsMode(TextUtils.CAP_MODE_CHARACTERS)) != 0; }
        });
    }

    final String pkg, hint;
    final int action;
    final boolean noEnter, password, multiline, textEditor;
    /** It is an editor of a web page, and not the address bar around it: only a browser gives a text these kinds. */
    final boolean web;
    /** It is a field to type into, of any kind. A page or button that only listens to keys is none. */
    final boolean field;
    private final Connection connection;
    private final Check input;
    /** What the editor gave right before {@link #addAtEnd}, {@link #replacePart}, {@link #typeAtCursor} or {@link #insert} typed. */
    private String was = "";
    /** What came after the new text then. */
    private String behind = "";
    /** What {@link #typeOver} has deleted, piece by piece. */
    private final List<String> deleted = new ArrayList<>();
    /** Android showed a text in the field that the keyboard did not find there, see {@link #lookBefore}. */
    private boolean unsure;

    ImeEditor(EditorInfo info, Connection connection) {
        this(info, () -> { }, connection);
    }

    ImeEditor(EditorInfo info, Check input, Connection connection) {
        this.input = input;
        pkg = info.packageName;
        hint = info.hintText == null ? "" : info.hintText.toString();
        action = info.imeOptions & EditorInfo.IME_MASK_ACTION;
        noEnter = (info.imeOptions & EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0;
        password = ScreenTree.isPasswordInputType(info.inputType);
        textEditor = (info.inputType & InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT;
        int kind = info.inputType & InputType.TYPE_MASK_VARIATION;
        web = textEditor && (kind == InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT || kind == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS);
        field = info.inputType != InputType.TYPE_NULL;
        multiline = (info.inputType & (InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE)) != 0;
        this.connection = connection;
    }

    boolean canSubmitDirect() {
        return !multiline && !noEnter && (action == EditorInfo.IME_ACTION_GO
                || action == EditorInfo.IME_ACTION_SEARCH || action == EditorInfo.IME_ACTION_SEND
                || action == EditorInfo.IME_ACTION_DONE);
    }

    /**
     * Whether something comes back through this connection. The app closes it when it opens the keyboard anew for this
     * field or another one, and drops what is sent through it without an error; Android names the next one a moment later.
     *
     * @param secret the field holds a password: its text is not asked for
     */
    boolean answers(boolean secret) {
        long asked = SystemClock.uptimeMillis();
        try {
            if (!secret && !password && connection.read(1) != null) return true;
            // Some editors never give their text and still take input.
            if (SystemClock.uptimeMillis() - asked <= SLOW_MS && connection.open()) return true;
        } catch (RuntimeException ignored) {
        }
        // A closed one says so at once. An app that is only slow still has it.
        return SystemClock.uptimeMillis() - asked > SLOW_MS;
    }

    private SurroundingText read(Check check, int limit) throws BridgeException {
        check.check();
        SurroundingText st = connection.read(limit);
        check.check();
        if (st == null || st.getText() == null) {
            throw BridgeException.notSent("ime_text_unavailable", "The editor did not supply surrounding text.");
        }
        int n = st.getText().length();
        // An unknown start is settled by write(), which selects the whole text.
        if ((st.getOffset() != 0 && st.getOffset() != UNKNOWN_OFFSET) || n >= limit
                || Math.min(st.getSelectionStart(), st.getSelectionEnd()) < 0
                || Math.max(st.getSelectionStart(), st.getSelectionEnd()) > n) {
            throw BridgeException.notSent("ime_text_incomplete", "Cannot establish the editor's text range.");
        }
        return st;
    }

    /** Ask the app to select all and check that this is the whole of {@code text}. */
    private void selectWhole(String text, Check check, int limit, int settle) throws BridgeException {
        input.check();
        connection.selectAll();
        SystemClock.sleep(settle);
        SurroundingText all = read(check, limit);
        if (!text.contentEquals(all.getText()) || Math.min(all.getSelectionStart(), all.getSelectionEnd()) != 0
                || Math.max(all.getSelectionStart(), all.getSelectionEnd()) != text.length()) throw uncertain();
    }

    private void moveToEnd(String text, Check check, int limit, int settle) throws BridgeException {
        int n = text.length();
        check.check();
        input.check();
        connection.select(n, n);
        SystemClock.sleep(settle);
        SurroundingText end = read(check, limit);
        if (end.getSelectionStart() != n || end.getSelectionEnd() != n
                || !text.contentEquals(end.getText())) throw uncertain();
    }

    private static BridgeException uncertain() {
        return BridgeException.unknown("ime_unverified", "The editor may have changed. Inspect it before retrying.");
    }

    boolean write(String text, boolean append, String nodeValue, Check check) throws BridgeException {
        return write(text, append, false, nodeValue, check);
    }

    /**
     * Selection itself can affect the phone. After that point a failure is never safe to retry blindly.
     *
     * @param words type like {@link #typeAtCursor}
     */
    boolean write(String text, boolean append, boolean words, String nodeValue, Check check) throws BridgeException {
        if (password) throw BridgeException.notSent("ime_password", "Cannot edit a password through the input connection.");
        boolean touched = false;
        try {
            boolean direct = nodeValue == null;
            int limit = direct ? DIRECT_LIMIT : Math.min(NODE_LIMIT, nodeValue.length() + 1);
            SurroundingText first = read(check, limit);
            String before = first.getText().toString();
            boolean blank = EditorText.blank(before) && before.indexOf('\ufffc') < 0;
            // Nobody has seen this text, and nothing would bring it back.
            if (direct && !append && !blank) throw holdsText();
            if (direct ? text.length() >= DIRECT_LIMIT - (append ? before.length() : 0)
                    : !before.equals(nodeValue)) {
                throw BridgeException.notSent("ime_text_incomplete", "Cannot verify the complete edit.");
            }
            // Selecting all of an empty text shows nothing. If the editor does not know
            // where its text starts either, only the new text can be checked, once written.
            boolean unknownStart = first.getOffset() == UNKNOWN_OFFSET;
            boolean unproven = direct && unknownStart && before.isEmpty();
            // Some editors never tell what they hold, and all of that would be selected here.
            boolean atCursor = direct && (before.isEmpty() || !append);
            int settle = unknownStart ? SETTLE_MS : 0;
            if (text.isEmpty() && (unproven || (atCursor && !before.isEmpty()))) {
                throw BridgeException.notSent("ime_text_incomplete", "Cannot verify that the editor is empty.");
            }
            // A short prefix at offset zero does not establish the end. Ask the app to
            // select all and check the actual selection and contents before writing.
            check.check();
            input.check();  // before touched: a pause here has sent nothing
            touched = true;
            int from = Math.min(first.getSelectionStart(), first.getSelectionEnd());
            int to = Math.max(first.getSelectionStart(), first.getSelectionEnd());
            boolean ready = atCursor;
            try {
                if (!atCursor) selectWhole(before, check, limit, settle);
                if (append && !before.isEmpty()) moveToEnd(before, check, limit, settle);
                check.check();
                input.check();
                ready = true;
            } finally {
                if (!ready) unselect(to);
            }
            if (words && !text.isEmpty()) putWords(text, check);
            else connection.commit(text);
            // Node edits have their own asynchronous verification. A formatter may
            // change the result, which is a delivered edit with value_matches=false.
            if (!direct) return true;
            String expected = atCursor ? before.substring(0, from) + text + before.substring(to) : before + text;
            int cursor = expected.length() - (atCursor ? before.length() - to : 0);
            SystemClock.sleep(settle);
            SurroundingText after = read(check, limit);
            if (!expected.contentEquals(after.getText())) return false;
            if (after.getSelectionStart() != cursor || after.getSelectionEnd() != cursor) {
                throw uncertain();
            }
            if (unproven) {
                check.check();
                selectWhole(expected, check, limit, settle);
                moveToEnd(expected, check, limit, settle);
            }
            return true;
        } catch (BridgeException e) {
            if (!touched) throw e;
            throw BridgeException.unknown(e.code, e.getMessage());
        } catch (RuntimeException e) {
            if (touched) throw uncertain();
            throw BridgeException.notSent("ime_text_unavailable", "Cannot read the editor.");
        }
    }

    private static BridgeException holdsText() {
        return BridgeException.notSent("replace_unsupported",
                "This editor already holds text, and the tree does not show which. Nothing was typed.")
                .put("hint", "append:true adds text at its end, and at_cursor:true where the cursor is. Only if all of it may go, also what the screen does not show, "
                        + "clear it first with phone_key select_all and backspace.");
    }

    /** The text around the cursor, for an editor that may not give all of it. */
    private static final class Spot {
        final String before, selected, after;
        /** All of the text that the editor gives. */
        final boolean whole;

        Spot(SurroundingText st, int limit) {
            String s = st.getText().toString();
            int from = Math.min(st.getSelectionStart(), st.getSelectionEnd());
            int to = Math.max(st.getSelectionStart(), st.getSelectionEnd());
            before = s.substring(0, from);
            selected = s.substring(from, to);
            after = s.substring(to);
            whole = st.getOffset() <= 0 && before.length() < limit && after.length() < limit;
        }
    }

    private Spot look(int limit) throws BridgeException {
        if (password) throw BridgeException.notSent("ime_password", "Cannot edit a password through the input connection.");
        try {
            return new Spot(connection.read(limit), limit);
        } catch (RuntimeException e) {
            // Also for a moment after the keyboard came back from another window, so it is worth another try.
            throw BridgeException.notSent("ime_changed", "The editor did not supply surrounding text.");
        }
    }

    /**
     * Reads first and checks then, once: each check asks the app for its window several times, which takes seconds
     * while the app is busy, and it has to be the last thing before the next input.
     */
    private Spot look(Check check) throws BridgeException {
        Spot s = look(LOOK_LIMIT);
        check.check();
        return s;
    }

    /**
     * The keyboard's session names only its app, so the text has to tell that it is the field that shows shown.
     *
     * @param shown null when Android does not show the field
     * @param blankToo an editor without text is fine: a new note may show some advice as its text
     */
    private Spot lookAt(String shown, boolean blankToo, Check check) throws BridgeException {
        Spot s = look(check);
        if (shown == null || blankToo && EditorText.blank(s.before + s.selected + s.after)) return s;
        if (!EditorText.sameField(shown, s.before + s.selected + s.after, !s.whole && LongText.mayBeCut(shown))) {
            BridgeException e = BridgeException.notSent("ime_changed", "The keyboard is not in this field.");
            // Chat pages draw their placeholder as text of the field.
            if (s.whole && EditorText.blank(s.before + s.selected + s.after)) {
                e.put("hint", "To the keyboard the field is empty. If its text is only a placeholder, call with text alone.");
            }
            throw e;
        }
        return s;
    }

    /**
     * The same for new text. A page can draw its placeholder as text of the field, which is none to the keyboard, and Android shows
     * a text that was just deleted for a moment longer.
     */
    private Spot lookBefore(String shown, Check check) throws BridgeException {
        unsure = false;
        try {
            return lookAt(shown, false, check);
        } catch (BridgeException e) {
            // Only an empty editor is told so.
            if (!web || !e.extra.has("hint")) throw e;
            SystemClock.sleep(LATE_MS);
            Spot s = look(check);
            if (!s.whole || !EditorText.blank(s.before + s.selected + s.after)) throw e;
            unsure = true;
            return s;
        }
    }

    /**
     * Puts text in place of all that a web page's editor holds, as a person does: select all, delete, type. The page can keep its
     * own copy of the text, and hears of no text that is set in another way.
     *
     * @param shown what Android shows of the field
     * @return the new text, for {@link #shows}
     */
    String typeOver(String text, String shown, Check check) throws BridgeException {
        deleted.clear();
        Spot s = lookBefore(shown, check);
        String held = s.before + s.selected + s.after;
        if (!s.whole) throw BridgeException.notSent("ime_text_incomplete", "This text is too long to select all of it.");
        // An editor for code gives only the lines on screen: the next ones come up then.
        for (int rounds = 0; !EditorText.blank(held) || rounds == 0 && held.indexOf('\ufffc') >= 0; rounds++) {
            if (rounds == 3) {
                throw BridgeException.unknown("ime_unverified", "The old text is deleted at least in part, but more of it keeps coming, so the new one"
                        + " was not typed. Read the screen before you go on.");
            }
            s = deleteAll(s, held, check);
            held = s.before + s.selected + s.after;
        }
        if (!text.isEmpty()) put(text);
        if (text.indexOf('\n') >= 0) {
            typeRest(s, text, check);
            moveBehind(true, text, s.after);
        }
        return typed(s, text, s.after);
    }

    /** @return what is left after a moment at the most */
    private Spot deleteAll(Spot s, String held, Check check) throws BridgeException {
        boolean selected = false;
        try {
            input.check();
            connection.selectAll();
            for (int tries = 0; !selected && tries < 3; tries++) {
                SystemClock.sleep(SETTLE_MS);
                s = look(check);
                selected = !s.selected.isEmpty() && EditorText.same(s.selected, held) && EditorText.blank(s.before + s.after);
            }
        } finally {
            if (!selected) unselect(held.length());
        }
        if (!selected) {
            if (EditorText.blank(held)) return s; // a picture that belongs to the empty editor
            throw BridgeException.notSent("ime_text_incomplete", "The editor does not let all of its text be selected.");
        }
        press(KeyEvent.KEYCODE_DEL, 0);
        if (deleted.isEmpty() || !EditorText.same(deleted.get(deleted.size() - 1), held)) deleted.add(held);
        for (int tries = 0; tries < 5; tries++) {
            SystemClock.sleep(SETTLE_MS);
            s = look(check);
            if (EditorText.blank(s.before + s.selected + s.after)) break;
        }
        return s;
    }

    /** What {@link #typeOver} has deleted, also when it did not come to an end: an editor for code gives its lines screen by screen. */
    List<String> deleted() {
        return deleted;
    }

    /** Whether only what Android shows can tell that the text is in, since the keyboard may be in another field. */
    boolean unsure() {
        return unsure;
    }

    /**
     * Some editors of a page drop all that comes behind the first line break when they hold text already. The rest goes in line by
     * line then, with the key that makes a new line and sends no message. A page can do something else with that key: after each one
     * the text has to be as it should.
     *
     * @param s right before text was typed
     */
    private void typeRest(Spot s, String text, Check check) throws BridgeException {
        String first = text.substring(0, text.indexOf('\n')), rest = text.substring(first.length());
        // An input has only one line.
        if (!web || !multiline || EditorText.blank(rest)) return;
        // A blank first line looks the same whether it arrived or not: the text can also be on its way.
        int most = EditorText.blank(first) ? 6 : 2;
        try {
            for (int looks = 0; looks < most; looks++) {
                SystemClock.sleep(SETTLE_MS);
                Spot n = look(LOOK_LIMIT);
                if (!n.whole || !n.selected.isEmpty() || !EditorText.same(n.before, s.before + first) || !EditorText.same(n.after, s.after)) return;
            }
        } catch (BridgeException e) {
            return; // the caller looks whether all of it is there
        }
        try {
            String before = s.before + first;
            boolean started = false;
            for (String line : rest.substring(1).split("\n", -1)) {
                check.check();
                press(KeyEvent.KEYCODE_ENTER, KeyEvent.META_SHIFT_ON | KeyEvent.META_SHIFT_LEFT_ON);
                if (!started) SystemClock.sleep(SETTLE_MS);
                started = true;
                requireLine(before, "", s.after);
                if (line.isEmpty()) continue;
                put(line);
                before += "\n" + line;
                requireLine(before, line, s.after);
            }
        } catch (BridgeException e) {
            throw BridgeException.unknown(e.code, "Only a part of the text was typed: " + e.getMessage());
        }
    }

    /** Waits a moment until before stands before the cursor and after behind it, with line, unless it is blank, in a line of its own. */
    private void requireLine(String before, String line, String after) throws BridgeException {
        for (int tries = 0; tries < 6; tries++) {
            if (tries > 0) SystemClock.sleep(60);
            Spot n = look(LOOK_LIMIT);
            if (n.whole && n.selected.isEmpty() && EditorText.same(n.before, before) && EditorText.same(n.after, after)
                    && (EditorText.blank(line) || EditorText.same(n.before.substring(n.before.lastIndexOf('\n') + 1), line))) return;
        }
        throw BridgeException.unknown("ime_unverified", "The page has done something else with a line break, such as sending what was there."
                + " Read the screen before you type again.");
    }

    /**
     * Adds text at the end, for an editor whose text can only be read in part: nothing that is there is
     * selected or written again. The key finds the end also where only what is on screen is loaded.
     *
     * @param shown what Android shows of the field
     * @return the new text and what is around it, for {@link #shows}
     */
    String addAtEnd(String text, String shown, Check check) throws BridgeException {
        lookBefore(shown, check);
        noBareEnter(text, "append_unsupported");
        pressEnd();
        Spot s;
        int tries = 0;
        do {
            SystemClock.sleep(SETTLE_MS);
            s = look(check);
        } while (!(s.selected.isEmpty() && EditorText.blank(s.after)) && ++tries < 5);
        if (tries == 5) {
            throw BridgeException.notSent("append_unsupported", "The cursor does not go to the end of this text. Nothing was typed.");
        }
        if (!text.isEmpty()) put(text);
        // Chromium counts a line break as one character, also where it makes a new paragraph of it: the cursor
        // is left inside the new text then, and the next key would go there.
        if (text.indexOf('\n') >= 0) {
            typeRest(s, text, check);
            try {
                pressEnd();
            } catch (BridgeException ignored) {
                // The text is in, and a pause or a lost connection does not change that.
            }
        }
        return typed(s, text, "");
    }

    /** Chromium makes the Enter key of a line break that comes alone, and that sends the message in many chats. */
    private static void noBareEnter(String text, String code) throws BridgeException {
        if (!text.equals("\n")) return;
        throw BridgeException.notSent(code, "A line break alone would press Enter, which can send a message. Nothing was typed.")
                .put("hint", "Pass the line break together with the text around it, or use phone_key enter.");
    }

    /**
     * Puts text in place of the one part that says old, by selecting that part; the same editors, the same answer.
     * What stays of that part is neither selected nor typed: a page builds what it is given anew, without the line
     * breaks, links and look that were there.
     *
     * @param plain the field has only text: with a limit to its length, it matters which end of the new text is typed last
     * @param words type like {@link #typeAtCursor}
     */
    String replacePart(String old, String text, String shown, boolean plain, boolean words, Check check) throws BridgeException {
        Spot s = lookAt(shown, false, check);
        if (!s.whole) {
            throw BridgeException.notSent("replace_unsupported", "This text is too long to search. Nothing was typed.");
        }
        noBareEnter(text, "replace_unsupported");
        String all = s.before + s.selected + s.after;
        if (old.indexOf('\n') >= 0 && LongText.find(all, old).count == 0) {
            throw BridgeException.notSent("no_match", "The editor does not contain the text in replace.")
                    .put("hint", "The tree leaves out blank lines of a web page. Pass a part of one line.");
        }
        LongText.Found place = PhoneAccessibilityService.onePlace(all, old);
        String part = all.substring(place.start, place.end), after = all.substring(place.end), rest = text;
        int from = place.start, to = place.end;
        int[] kept = plain ? new int[2] : LongText.kept(all, place, text);
        boolean same = part.equals(text), selected = same;
        try {
            // Not every editor takes the smaller place, least of all when that is only a cursor: then the whole part.
            for (int tries = kept[0] + kept[1] > 0 ? -2 : 0; !selected && tries < 3; tries++) {
                from = place.start + (tries < 0 ? kept[0] : 0);
                to = place.end - (tries < 0 ? kept[1] : 0);
                rest = tries < 0 ? text.substring(kept[0], text.length() - kept[1]) : text;
                input.check();
                connection.select(from, to);
                SystemClock.sleep(SETTLE_MS);
                s = look(check);
                selected = s.before.length() == from && s.selected.length() == to - from
                        && (s.before + s.selected + s.after).startsWith(part, place.start);
            }
        } finally {
            if (!selected) unselect(place.end);
        }
        if (!selected) {
            throw BridgeException.notSent("replace_unsupported", "The editor does not let that part be selected. Nothing was typed.");
        }
        if (rest.isEmpty()) press(KeyEvent.KEYCODE_DEL, 0);
        else if (!same && words) putWords(rest, check);
        else if (!same) put(rest);
        if (to < place.end) moveBehind(true, text, after);
        behind = after;
        was = s.before + s.selected + s.after;
        return EditorText.around(all.substring(0, place.start), text, after);
    }

    /**
     * Selects the one part that says text, or the one with that index, and leaves the rest to the next input: a button
     * of a toolbar, or a key.
     *
     * @param shown what Android shows of the field, or null
     */
    void selectPart(String text, Integer index, String shown, Check check) throws BridgeException {
        Spot s = lookAt(shown, false, check);
        String all = s.before + s.selected + s.after;
        if (!s.whole) throw BridgeException.notSent("ime_text_incomplete", "This text is too long to search. Nothing was selected.");
        LongText.Found place = LongText.findAlike(all, text, index == null ? 0 : index);
        if (place.count == 0) {
            throw BridgeException.notSent("no_match", "The field does not contain this text.")
                    .put("hint", "text must equal a part of the field letter for letter. The tree leaves out blank lines of a web page: pass a part of one line.")
                    .withScreen();
        }
        if (index == null ? place.count > 1 : index >= place.count) {
            throw BridgeException.notSent(index == null ? "ambiguous_text" : "no_match", "This text occurs " + place.count + " times in the field.")
                    .put("hint", "Say with index which one is meant: 0 is the first.").withScreen();
        }
        String part = all.substring(place.start, place.end);
        boolean selected = false;
        try {
            for (int tries = 0; tries < 3; tries++) {
                input.check();
                connection.select(place.start, place.end);
                SystemClock.sleep(SETTLE_MS);
                s = look(check);
                selected = s.before.length() == place.start && s.selected.equals(part);
                if (selected) return;
            }
        } finally {
            if (!selected) unselect(place.end);
        }
        throw BridgeException.notSent("unsupported", "The editor does not let that part be selected.")
                .put("hint", "Select it by touch: phone_click with long_click or double_click on the word.");
    }

    /**
     * Types text at the cursor, a word at a time as a keyboard does: Samsung Notes takes a long piece for a
     * paste, breaks the line after it and moves the cursor on. Selects nothing, since a note also holds
     * drawings, lists and pages that no text shows.
     *
     * @param add the caller knows that there is text already
     * @param atEnd put the cursor behind that text first
     */
    String typeAtCursor(String text, boolean add, boolean atEnd, String shown, Check check) throws BridgeException {
        Spot s = lookAt(shown, true, check);
        if (!add && !EditorText.blank(s.before + s.selected + s.after)) throw PhoneAccessibilityService.holdsNote();
        if (atEnd) s = goToEnd(s, check);
        else nothingSelected(s);
        putWords(text, check);
        return typed(s, text, s.after);
    }

    /** Puts the cursor behind all of the text that the editor gives, and makes sure that it is there. */
    private Spot goToEnd(Spot s, Check check) throws BridgeException {
        String all = s.before + s.selected + s.after;
        for (int tries = 0; s.whole && !(s.selected.isEmpty() && s.after.isEmpty()) && tries < 3; tries++) {
            input.check();
            connection.select(all.length(), all.length());
            SystemClock.sleep(SETTLE_MS);
            s = look(check);
        }
        if (s.selected.isEmpty() && s.after.isEmpty() && all.equals(s.before)) return s;
        throw BridgeException.notSent("append_unsupported", "The cursor does not go to the end of this text. Nothing was typed.")
                .put("hint", "Click behind the last word, then call with at_cursor:true, without append.");
    }

    private void putWords(String text, Check check) throws BridgeException {
        boolean typed = false;
        long checked = SystemClock.uptimeMillis(), gap = 100;
        try {
            for (String word : EditorText.words(text)) {
                long t = SystemClock.uptimeMillis();
                if (t - checked > gap) {
                    check.check();
                    checked = SystemClock.uptimeMillis();
                    // In a busy app the checks would take all of the time.
                    gap = Math.min(1000, Math.max(100, 5 * (checked - t)));
                }
                input.check();
                typed = true;
                connection.commit(word);
            }
        } catch (BridgeException e) {
            if (!typed) throw e;
            throw BridgeException.unknown(e.code, "Only a part of the text was typed: " + e.getMessage());
        } catch (RuntimeException e) {
            throw uncertain();
        }
    }

    private static void nothingSelected(Spot s) throws BridgeException {
        if (s.selected.isEmpty()) return;
        throw BridgeException.notSent("unknown_selection", "Text is selected, and typing would replace it.")
                .put("hint", "To replace it, delete it first with phone_key backspace. To keep it, tap inside the text to place the cursor. Then repeat the call.");
    }

    /**
     * Types text at the cursor of any other editor, in one piece: a page takes a line break that comes alone for the
     * Enter key, and leaves the cursor inside a text with line breaks, where a second piece would go.
     */
    String insert(String text, String shown, Check check) throws BridgeException {
        Spot s = lookBefore(shown, check);
        nothingSelected(s);
        noBareEnter(text, "at_cursor_unsupported");
        if (!text.isEmpty()) put(text);
        if (text.indexOf('\n') >= 0) {
            typeRest(s, text, check);
            moveBehind(s.whole, text, s.after);
        }
        return typed(s, text, s.after);
    }

    /** Puts the cursor behind text, which after follows, when the editor left it further up. The text is in, so nothing here is an error. */
    private void moveBehind(boolean whole, String text, String after) {
        try {
            SystemClock.sleep(SETTLE_MS);
            Spot n = look(LOOK_LIMIT);
            int end = n.before.length() + n.after.length() - after.length();
            if (!whole || !n.whole || !n.selected.isEmpty() || n.before.length() >= end
                    || !EditorText.same(n.after.substring(end - n.before.length()), after)) return;
            // A line break the editor put in by itself, such as before a mention, is not part of the text.
            String all = n.before + n.after;
            boolean word = !Character.isWhitespace(text.charAt(text.length() - 1));
            while (word && end > n.before.length() && Character.isWhitespace(all.charAt(end - 1))) end--;
            if (end == n.before.length()) return;
            input.check();
            connection.select(end, end);
        } catch (BridgeException | RuntimeException ignored) {
        }
    }

    private String typed(Spot s, String text, String after) {
        behind = after;
        was = s.before + s.selected + s.after;
        return EditorText.around(s.before, text, after);
    }

    String was() {
        return was;
    }

    String behind() {
        return behind;
    }

    /** Whether the text at the cursor has around in it, the answer of one of the four above; for was see {@link EditorText#shows}. */
    boolean shows(String around, String was) {
        try {
            Spot s = look(was == null || !EditorText.shows(was, around) ? 1000 : LOOK_LIMIT);
            return EditorText.shows(s.before + s.selected + s.after, around, was);
        } catch (BridgeException e) {
            return false;
        }
    }

    /** Whether text is all that the editor holds, see {@link #typeOver}. */
    boolean holds(String text, String before) {
        try {
            Spot s = look(LOOK_LIMIT);
            return EditorText.isAll(s.before + s.selected + s.after, text, before);
        } catch (BridgeException e) {
            return false;
        }
    }

    /** What stays selected would be lost with the next key. */
    private void unselect(int cursor) {
        try {
            input.check();
            connection.select(cursor, cursor);
        } catch (BridgeException | RuntimeException ignored) {
        }
    }

    private void put(String text) throws BridgeException {
        input.check();
        try {
            connection.commit(text);
        } catch (RuntimeException e) {
            throw uncertain();
        }
    }

    private void pressEnd() throws BridgeException {
        press(KeyEvent.KEYCODE_MOVE_END, KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON);
    }

    private void press(int keyCode, int meta) throws BridgeException {
        long t = SystemClock.uptimeMillis();
        input.check();
        try {
            connection.sendKey(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, keyCode, 0, meta));
            connection.sendKey(new KeyEvent(t, t, KeyEvent.ACTION_UP, keyCode, 0, meta));
        } catch (RuntimeException e) {
            throw uncertain();
        }
    }

    void submit() throws BridgeException {
        input.check();
        try {
            connection.submit(action);
        } catch (RuntimeException e) {
            throw uncertain();
        }
    }

    void sendKey(int keyCode, int meta) throws BridgeException {
        if (password) throw BridgeException.notSent("ime_password", "Cannot send keys to a password field.");
        long t = SystemClock.uptimeMillis();
        input.check();
        try {
            connection.sendKey(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, keyCode, 0, meta));
            input.check();
            connection.sendKey(new KeyEvent(t, t, KeyEvent.ACTION_UP, keyCode, 0, meta));
        } catch (RuntimeException e) {
            throw uncertain();
        }
    }

    void selectAllOnly() throws BridgeException {
        if (password) throw BridgeException.notSent("ime_password", "Cannot select text in a password field.");
        input.check();
        try {
            connection.selectAll();
        } catch (RuntimeException e) {
            throw uncertain();
        }
    }
}
