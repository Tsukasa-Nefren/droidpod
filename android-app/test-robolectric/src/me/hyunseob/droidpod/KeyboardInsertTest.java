package me.hyunseob.droidpod;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.graphics.Rect;
import android.os.SystemClock;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.SurroundingText;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.util.ReflectionHelpers;

/** phone_type into editors that show Android less than they hold: mail and notes in a web page, and a note of Samsung Notes. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = {33, 35})
public class KeyboardInsertTest {
    private static final String APP = "com.example.mail";
    private static final String DRAFT = "Dear Anna,\n\nthe meeting  moves to Monday.\n\n\nBest regards\nBen";
    private A11y a;
    private RpcDispatcher rpc;
    private Editor editor;
    private Node field;
    /** What reached the field itself instead of the keyboard's connection. */
    private final List<String> sent = new ArrayList<>();

    /** The service with a view that has the focus, which Robolectric cannot tell. */
    public static class Service extends PhoneAccessibilityService {
        static AccessibilityNodeInfo focused;
        @Override public AccessibilityNodeInfo findFocus(int focus) {
            return focused;
        }
    }

    /** The editor behind the keyboard's connection: it holds the text as it is, and knows no offsets, like Chromium. */
    private final class Editor implements ImeEditor.Connection {
        String text;
        int start, end, offset = -1;
        boolean endKey = true, selects = true, selectsAll, readable = true;
        /** Chromium leaves the cursor so far before the end of a text with line breaks. */
        int shortBy;
        /** What it puts behind a text with line breaks by itself. */
        String extra = "";
        final List<String> steps = new ArrayList<>();
        Runnable onStep = () -> { }, onSelect = () -> { }, onRead = () -> { }, onDelete = () -> { }, onEnter;

        Editor(String text) {
            this.text = text;
            start = end = Math.min(3, text.length());
        }
        public SurroundingText read(int limit) {
            onRead.run();
            return readable ? new SurroundingText(text, start, end, offset) : null;
        }
        public void selectAll() {
            steps.add("select all");
            if (!selectsAll) return;
            start = 0;
            end = text.length();
        }
        public void select(int s, int e) {
            steps.add("select");
            if (!selects) return;
            start = s;
            end = e;
            onSelect.run();
        }
        public void commit(String s) {
            steps.add(s);
            text = text.substring(0, start) + s + (s.contains("\n") ? extra : "") + text.substring(end);
            start = end = start + s.length() - (s.contains("\n") ? shortBy : 0);
            onStep.run();
        }
        public void submit(int action) {
            steps.add("submit");
        }
        public void sendKey(KeyEvent e) {
            if (e.getAction() != KeyEvent.ACTION_DOWN) return;
            steps.add((e.isCtrlPressed() ? "ctrl+" : "") + (e.getKeyCode() == KeyEvent.KEYCODE_MOVE_END ? "end" : e.getKeyCode()));
            if (e.getKeyCode() == KeyEvent.KEYCODE_DEL) {
                text = text.substring(0, start) + text.substring(end);
                end = start;
                onDelete.run();
            } else if (e.getKeyCode() == KeyEvent.KEYCODE_ENTER && onEnter != null) {
                onEnter.run();
            } else if (e.getKeyCode() == KeyEvent.KEYCODE_ENTER && e.isShiftPressed()) {
                text = text.substring(0, start) + "\n" + text.substring(end);
                start = ++end;
            } else if (endKey) {
                start = end = text.length();
            }
        }
    }

    @Before public void setup() throws Exception {
        TestApp.reset();
        A11y.reset();
        Service.focused = null;
        a = new A11y(Service.class);
        PhoneAccessibilityService.instance = a.service;
        rpc = new RpcDispatcher(a.service);
    }

    /** The variation of the text that the next session names. */
    private int kind;

    private void session(String text) {
        EditorInfo info = new EditorInfo();
        info.packageName = APP;
        info.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | kind;
        editor = new Editor(text);
        ReflectionHelpers.setField(a.service, "currentEditor", new ImeEditor(info,
                () -> InputPauseGuard.beforeInput(a.service), editor));
    }

    /** What accessibility makes of a web page's text. */
    private static String flat(String s) {
        return s.replaceAll("\n+", "\n").replaceAll(" +", " ");
    }

    /** A field of a web page that shows its text without blank lines, and takes a new text as Chrome does. */
    private void web(String text, boolean multiLine) {
        sent.clear();
        field = Node.of(APP, "android.widget.EditText", 0, 0, 320, 400).edit().focus().text(flat(text));
        field.info.setMultiLine(multiLine);
        // The browser says what kind an input is, and nothing of an editor that the page has made.
        if (!multiLine) field.inputType(InputType.TYPE_CLASS_TEXT);
        field.info.getExtras().putCharSequence("AccessibilityNodeInfo.chromeRole", "textField");
        shadowOf(field.info).setOnPerformActionListener((action, args) -> {
            sent.add("action " + action);
            if (action != AccessibilityNodeInfo.ACTION_SET_TEXT) return true;
            editor.text = args.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE).toString();
            field.text(flat(editor.text));
            return true;
        });
        a.clear().app("Mail", field);
        Service.focused = field.info;
        session(text);
    }

    /** The same, but not a textarea: the tree also shows the parts such an editor is made of. */
    private void rich(String text) {
        web(text, true);
        field.add(Node.of(APP, "android.widget.TextView", 0, 0, 320, 60).text(flat(text)));
        field.into(field.info.getWindow());
    }

    private JSONObject type(String params) throws Exception {
        return call("type", params);
    }

    private JSONObject call(String action, String params) throws Exception {
        Thread clock = new Thread(() -> {
            try {
                while (!Thread.currentThread().isInterrupted()) {
                    Thread.sleep(5);
                    ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(25));
                }
            } catch (InterruptedException done) {
                Thread.currentThread().interrupt();
            }
        });
        clock.start();
        try {
            return rpc.dispatch(action, new JSONObject(params).put("return_tree", false), SystemClock.uptimeMillis() + 20000, "test", 0);
        } finally {
            clock.interrupt();
            clock.join(1000);
        }
    }

    private JSONObject refused(String params, String code) throws Exception {
        String before = editor.text;
        JSONObject r = type(params);
        assertEquals(r.toString(), code, r.optString("error_code"));
        assertEquals(r.toString(), "not_sent", r.getString("outcome"));
        assertEquals("nothing was typed", before, editor.text);
        assertFalse(sent.toString(), sent.contains("action " + AccessibilityNodeInfo.ACTION_SET_TEXT));
        return r;
    }

    /** A page that draws a formula itself has a field without a place on the screen, which only catches the keys. */
    @Test public void aFieldThatOnlyCatchesKeysGetsKeys() throws Exception {
        for (boolean keeps : new boolean[] {false, true}) {
            for (boolean append : new boolean[] {false, true}) {
                web("", true);
                field.info.getExtras().putBoolean("AccessibilityNodeInfo.offscreen", true);
                editor.onStep = () -> {
                    if (!keeps) editor.text = "";
                    editor.start = editor.end = editor.text.length();
                    field.text(editor.text);
                };
                JSONObject r = type("{\"text\":\"y=x^2\",\"append\":" + append + "}");
                assertEquals(r.toString(), "ime_insert", r.optString("method"));
                assertTrue(r.toString(), editor.steps.contains("y=x^2"));
                assertFalse("set", sent.contains("action " + AccessibilityNodeInfo.ACTION_SET_TEXT));
                assertEquals(r.toString(), keeps ? Boolean.TRUE : JSONObject.NULL, r.get("value_matches"));
                assertTrue(r.toString(), r.getString("hint").contains("phone_screenshot"));
            }
        }
        // Without a keyboard there is only the field, and nobody knows what the page makes of it.
        web("", true);
        field.info.getExtras().putBoolean("AccessibilityNodeInfo.offscreen", true);
        ReflectionHelpers.setField(a.service, "currentEditor", null);
        JSONObject r = type("{\"text\":\"y=x^2\"}");
        assertEquals(r.toString(), "set_text", r.optString("method"));
        assertTrue(r.toString(), r.getString("hint").contains("at_cursor:true"));
    }

    /**
     * The box of a translator is an editor that the page has made itself: a text that is set there is gone at once, and only what
     * the keyboard types stays. An input that is empty again has made something of the text, as a tag: it does not get it twice.
     */
    @Test public void anEditorThatPutsItsOwnTextBackGetsKeys() throws Exception {
        kind = InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT;
        for (String what : new String[] {"line", "parts", "tag", "chip", "deaf", "forgets", "submit"}) {
            boolean tag = what.equals("tag"), chip = what.equals("chip"), typed = !tag, deaf = what.equals("deaf"), forgets = what.equals("forgets");
            if (what.equals("parts")) rich("");
            else web(tag ? "" : "\n", !tag);
            Node page = Node.of(APP, "android.webkit.WebView", 0, 0, 320, 470);
            page.info.getExtras().putCharSequence("AccessibilityNodeInfo.chromeRole", "rootWebArea");
            a.clear().app("Mail", page.add(field));
            shadowOf(field.info).setOnPerformActionListener((action, args) -> {
                sent.add("action " + action);
                return true;
            });
            editor.text = "";
            editor.start = editor.end = 0;
            int[] reads = {0};
            // Its own copy can win a moment later, too.
            editor.onRead = () -> {
                if (forgets && !editor.steps.isEmpty() && ++reads[0] == 4) {
                    editor.text = "";
                    editor.start = editor.end = 0;
                }
            };
            editor.onStep = () -> {
                if (deaf || chip) editor.text = "";
                if (chip) a.clear().app("Mail", page.add(Node.of(APP, "android.widget.TextView", 0, 400, 320, 440).text("Nice weather")));
                editor.start = editor.end = editor.text.length();
                field.text(deaf || chip || forgets ? "\n" : editor.text);
            };
            JSONObject r = type("{\"text\":\"Nice weather\"" + (what.equals("submit") ? ",\"submit\":true}" : "}"));
            assertEquals(what + r, "sent", r.getString("outcome"));
            assertEquals(what + r, typed ? 0 : 1, java.util.Collections.frequency(sent, "action " + AccessibilityNodeInfo.ACTION_SET_TEXT));
            assertEquals(what + r, typed ? "ime_insert" : "set_text", r.getString("method"));
            assertEquals(what + editor.steps, typed ? 1 : 0, java.util.Collections.frequency(editor.steps, "Nice weather"));
            boolean in = typed && !deaf && !chip && !forgets;
            assertEquals(what + r, in, r.getBoolean("value_matches"));
            assertEquals(what + r, !in, r.optString("hint").contains("Look at the screen first"));
            assertEquals(what + r, !typed, r.optString("hint").contains("at_cursor:true"));
            if (in) assertEquals(what + r, "Nice weather", r.getString("value"));
        }
    }

    /** Such an editor can open the keyboard's connection only for a finger, and text that is in it already stays. */
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(shadows = Live.class)
    public void anEditorThatPutsItsOwnTextBackIsTouched() throws Exception {
        for (String what : new String[] {"opens", "stays closed", "page is late", "address bar, opens", "address bar"}) {
            boolean opens = what.endsWith("opens"), late = what.equals("page is late"), bar = what.startsWith("address bar");
            kind = InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT;
            web("\n", true);
            Live.field = field.info;
            shadowOf(field.info).setOnPerformActionListener((action, args) -> {
                sent.add("action " + action);
                return true;
            });
            ReflectionHelpers.setField(a.service, "currentEditor", null);
            shadowOf(a.service).getGesturesDispatched().clear();
            Node box = field;
            // Without a text it looks like the empty field to the keyboard.
            kind = InputType.TYPE_TEXT_VARIATION_URI;
            if (bar) session("");
            Editor address = editor;
            kind = InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT;
            JSONObject r = withTouch("type", "{\"text\":\"Nice weather\"}", new Rect(0, 0, 320, 400), () -> {
                if (!opens && !late) return;
                session(late ? "Nice weather" : "");
                editor.onStep = () -> box.text(editor.text);
                if (late) box.text(editor.text);
            });
            assertEquals(what + r, "sent", r.getString("outcome"));
            if (bar) assertEquals(what, "[]", address.steps.toString());
            assertEquals("one touch", 1, shadowOf(a.service).getGesturesDispatched().size());
            assertTrue(r.toString(), r.getJSONObject("touched").getInt("y") < 400);
            assertEquals(what + r, opens || late, r.getBoolean("value_matches"));
            assertEquals(what + r, opens ? "ime_insert" : "set_text", r.getString("method"));
            assertEquals(what + r, !opens && !late, r.optString("hint").contains("at_cursor:true"));
            assertEquals(what, opens ? "[Nice weather]" : "[]", editor.steps.toString());
        }
        // One that holds text, too, but not where a link would be touched.
        for (String what : new String[] {"words", "links", "card", "stays closed"}) {
            boolean opens = what.equals("words"), card = what.equals("card"), link = what.equals("links") || card;
            web("Old words", true);
            Live.field = field.info;
            Node box = field;
            for (int x = 0; link && x < 320; x += card ? 320 : 80) {
                Node part = Node.of(APP, "android.view.View", x, 0, x + (card ? 320 : 80), 400).text("Old words").click();
                part.info.getExtras().putCharSequence("AccessibilityNodeInfo.chromeRole", "link");
                field.add(part);
            }
            if (link) field.into(field.info.getWindow());
            ReflectionHelpers.setField(a.service, "currentEditor", null);
            shadowOf(a.service).getGesturesDispatched().clear();
            Runnable open = () -> {
                if (!opens) return;
                session("Old words");
                editor.selectsAll = true;
                editor.onStep = () -> box.text(editor.text);
            };
            JSONObject r = link ? type("{\"text\":\"Nice weather\"}") : withTouch("type", "{\"text\":\"Nice weather\"}", null, open);
            assertEquals(what + r, link ? 0 : 1, shadowOf(a.service).getGesturesDispatched().size());
            assertEquals(what + r, opens ? "ime_insert" : "set_text", r.getString("method"));
            assertTrue(what + r, r.getBoolean("value_matches"));
            assertEquals(what + r, "Old words", r.getString("value_before"));
            assertEquals(what + r, !opens, r.optString("hint").contains("the page may not know of it"));
            if (opens) assertEquals(what, "Nice weather", editor.text);
        }
        rich("Old words");
        shadowOf(field.info).setOnPerformActionListener((action, args) -> true);
        shadowOf(a.service).getGesturesDispatched().clear();
        JSONObject r = type("{\"text\":\"Nice weather\"}");
        assertFalse(r.toString(), r.getBoolean("value_matches"));
        assertEquals("it does not let its text be selected", "[select all, select]", editor.steps.toString());
        assertEquals(r.toString(), "Old words", r.getString("value_before"));
        assertTrue(r.toString(), r.getString("hint").contains("phone_key select_all"));
        assertTrue(shadowOf(a.service).getGesturesDispatched().isEmpty());
    }

    /**
     * The page hears nothing of a text that is set by an action: a translator goes on with the old one. So its editor gets the new
     * text as from a person, who selects all, deletes and types.
     */
    @Test public void aTextThatIsThereIsTypedOver() throws Exception {
        for (String what : new String[] {"words", "nothing", "lines", "lines, cut", "placeholder", "picture", "comes back", "paused", "closes", "swallows"}) {
            boolean lines = what.startsWith("lines"), cut = what.endsWith("cut"), empty = what.equals("placeholder") || what.equals("picture");
            boolean back = what.equals("comes back"), paused = what.equals("paused"), closes = what.equals("closes"), swallows = what.equals("swallows");
            kind = InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT;
            rich(empty ? "Write something" : "Old words");
            if (empty) {
                editor.text = what.equals("picture") ? "\ufffc" : "";
                editor.start = editor.end = 0;
            }
            editor.selectsAll = !what.equals("picture");
            editor.onDelete = () -> {
                field.text(back ? "Old words" : "");
                if (paused) TestApp.prefs().edit().putBoolean(Prefs.KEY_PAUSED, true).commit();
                if (closes) ReflectionHelpers.setField(a.service, "currentEditor", null);
            };
            editor.onStep = () -> {
                // Slate and others: only what comes before the first new line goes in.
                if (cut && editor.text.contains("\n") && editor.steps.get(editor.steps.size() - 1).contains("\n")) {
                    editor.text = editor.text.substring(0, editor.text.indexOf('\n'));
                }
                if (back) editor.text = "Old words";
                if (swallows) editor.text = "New";
                editor.start = editor.end = editor.text.length();
                field.text(flat(editor.text));
            };
            String text = what.equals("nothing") ? "" : lines ? "New words\n\nand more\nto read" : "New words";
            JSONObject r = type(new JSONObject().put("text", text).toString());
            TestApp.prefs().edit().putBoolean(Prefs.KEY_PAUSED, false).commit();
            String told = what + r + editor.steps;
            assertFalse(told, sent.contains("action " + AccessibilityNodeInfo.ACTION_SET_TEXT));
            assertEquals(told, empty ? 0 : 1, java.util.Collections.frequency(editor.steps, "" + KeyEvent.KEYCODE_DEL));
            // Nothing that was read leaves a paused phone.
            if (!empty) assertEquals(told, paused ? "" : "Old words", r.optString("value_before"));
            if (paused || closes) {
                assertEquals(told, "unknown", r.getString("outcome"));
                if (closes) assertTrue(told, r.getString("error").startsWith("The old text is deleted"));
                assertFalse(told, editor.steps.contains("New words"));
                continue;
            }
            assertEquals(told, "sent", r.getString("outcome"));
            assertEquals(told, "ime_insert", r.getString("method"));
            assertEquals(told, !back && !swallows, r.getBoolean("value_matches"));
            String hint = r.optString("hint");
            assertEquals(told, back, hint.startsWith("The page has put its own text back."));
            assertEquals(told, swallows, hint.startsWith("The field does not show the text as it was given"));
            assertFalse(told, hint.contains("select_all"));
            if (!back && !swallows) assertEquals(told, text, what.equals("picture") ? editor.text.replace("\ufffc", "") : editor.text);
        }
    }

    /** Some editors keep only the first line. What the key for a new line does then nobody knows: a chat can send what is there. */
    @Test public void aLineBreakThatDoesSomethingElseEndsIt() throws Exception {
        for (String what : new String[] {"sends", "sends late", "does nothing", "one line only"}) {
            for (String how : new String[] {"", ",\"at_cursor\":true", ",\"append\":true"}) {
                boolean one = what.startsWith("one");
                kind = InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT;
                web(how.contains("append") ? "Dear Anna, " : "", true);
                if (one) {
                    EditorInfo info = new EditorInfo();
                    info.packageName = APP;
                    info.inputType = InputType.TYPE_CLASS_TEXT | kind;
                    ReflectionHelpers.setField(a.service, "currentEditor", new ImeEditor(info, () -> InputPauseGuard.beforeInput(a.service), editor));
                }
                Node box = field;
                List<String> messages = new ArrayList<>();
                int[] reads = {0};
                Runnable send = () -> {
                    messages.add(editor.text);
                    editor.text = "";
                    editor.start = editor.end = 0;
                    box.text("");
                };
                editor.onStep = () -> {
                    String last = editor.steps.get(editor.steps.size() - 1);
                    if (last.contains("\n")) editor.text = editor.text.substring(0, editor.text.indexOf('\n'));
                    editor.start = editor.end = editor.text.length();
                    box.text(editor.text);
                };
                editor.onEnter = () -> {
                    if (what.equals("sends")) send.run();
                    if (what.equals("sends late")) reads[0] = 1;
                };
                editor.onRead = () -> {
                    if (reads[0] > 0 && ++reads[0] == 4) send.run();
                };
                JSONObject r = type("{\"text\":\"" + "Hi\\nsee you\\nbye\"" + how + "}");
                String told = what + how + r + editor.steps + messages;
                assertTrue(told, messages.size() <= 1);
                assertFalse(told, editor.steps.contains("bye"));
                if (one) {
                    assertFalse(told, editor.steps.contains("" + KeyEvent.KEYCODE_ENTER));
                    assertFalse(told, Boolean.TRUE.equals(r.opt("value_matches")));
                } else {
                    assertEquals(told, "unknown", r.getString("outcome"));
                    assertTrue(told, r.getString("error").startsWith("Only a part of the text was typed"));
                }
            }
        }
    }

    /** "\nPS" behind a text: nothing of it is in Lexical, which drops all from the first line break on, or it is only late. */
    @Test public void aTextThatBeginsWithALineBreakGoesInOnce() throws Exception {
        for (String what : new String[] {"dropped", "late"}) {
            for (String how : new String[] {"append", "at_cursor"}) {
                kind = InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT;
                web("Dear Anna", true);
                editor.start = editor.end = editor.text.length();
                Node box = field;
                int[] reads = {0};
                editor.onStep = () -> {
                    if (editor.steps.get(editor.steps.size() - 1).startsWith("\n")) {
                        editor.text = "Dear Anna";
                        reads[0] = 1;
                    }
                    editor.start = editor.end = editor.text.length();
                    box.text(editor.text);
                };
                editor.onRead = () -> {
                    if (!what.equals("late") || reads[0] == 0 || ++reads[0] != 5) return;
                    editor.text += "\nsee you\nBen";
                    editor.start = editor.end = editor.text.length();
                    box.text(editor.text);
                };
                JSONObject r = type("{\"text\":\"\\nsee you\\nBen\",\"" + how + "\":true}");
                assertEquals(what + how + r + editor.steps, "Dear Anna\nsee you\nBen", editor.text);
                assertTrue(what + how + r, r.getBoolean("value_matches"));
                assertEquals(what + how + editor.steps, what.equals("dropped"), editor.steps.contains("" + KeyEvent.KEYCODE_ENTER));
            }
        }
    }

    /** An editor for code gives the lines on screen, and the next ones once those are deleted: the answer has them all. */
    @Test public void allThatWasDeletedIsInTheAnswer() throws Exception {
        for (boolean ends : new boolean[] {true, false}) {
            kind = InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT;
            web("line one", true);
            Node box = field;
            Node scroller = Node.of(APP, "android.view.View", 0, 0, 320, 400).scroll().add(field);
            scroller.info.getExtras().putCharSequence("AccessibilityNodeInfo.chromeRole", "genericContainer");
            a.clear().app("Editor", scroller);
            editor.selectsAll = true;
            int[] screens = {0};
            editor.onDelete = () -> {
                if (++screens[0] < 3 || !ends) editor.text = "line " + (screens[0] + 1);
                box.text(editor.text);
            };
            editor.onStep = () -> box.text(editor.text);
            JSONObject r = type("{\"text\":\"let b = 2\"}");
            assertEquals(r.toString(), ends ? "sent" : "unknown", r.getString("outcome"));
            assertEquals(r.toString(), "line one\nline 2\nline 3", r.getString("value_before"));
            assertTrue(r.toString(), r.getBoolean("value_before_may_be_cut"));
            if (!ends) assertTrue(r.toString(), r.getString("error").startsWith("The old text is deleted at least in part"));
            if (ends) assertEquals("let b = 2", editor.text);
        }
    }

    /** The page can put its text back a moment after it took the new one, while the tree still shows the old one, or drop line breaks. */
    @Test public void whatThePageTakesBackIsNotThere() throws Exception {
        String old = "The rooms are booked, the food is ordered and the invitations went out on Monday. See you there, and bring a friend along.";
        for (String what : new String[] {"puts back", "cuts", "greeting", "one line"}) {
            kind = InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT;
            web(old, true);
            Node box = field;
            editor.selectsAll = true;
            int[] reads = {0};
            String text = what.equals("greeting") ? "Dear Anna, " + old : what.equals("one line") ? "First\nSecond" : "Something else";
            editor.onStep = () -> {
                reads[0] = 1;
                if (what.equals("one line")) editor.text = "First Second";
                if (what.equals("greeting")) editor.text = old;
                editor.start = editor.end = editor.text.length();
                if (what.equals("one line")) box.text(editor.text);
            };
            editor.onRead = () -> {
                if (reads[0] == 0 || ++reads[0] != 4 || what.equals("one line")) return;
                editor.text = what.equals("cuts") ? "Something" : old;
                editor.start = editor.end = editor.text.length();
            };
            JSONObject r = type(new JSONObject().put("text", text).put("submit", true).toString());
            assertFalse(what + r, r.getBoolean("value_matches"));
            assertFalse(what + r, r.optBoolean("submit_sent"));
        }
    }

    /** The keyboard finds nothing where the tree shows a text: only the tree can tell then that the new one is in. */
    @Test public void aKeyboardThatMayBeInAnotherFieldProvesNothing() throws Exception {
        for (boolean shows : new boolean[] {true, false}) {
            kind = InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT;
            web("Old words", true);
            Node box = field;
            editor.text = "";
            editor.start = editor.end = 0;
            editor.onStep = () -> {
                if (shows) box.text(editor.text);
            };
            JSONObject r = type("{\"text\":\"New words\"}");
            assertEquals(r.toString(), shows, r.getBoolean("value_matches"));
        }
    }

    /** A code editor in a frame that calls itself a field, too. The frame takes no text; two fields in it are fields of their own. */
    @Test public void theFieldAroundAnEditorIsNotTheEditor() throws Exception {
        for (String what : new String[] {"frame", "frame, late", "small field", "document", "input", "two fields"}) {
            boolean frame = what.startsWith("frame"), small = what.equals("small field");
            kind = InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT;
            web("let a = 1", true);
            editor.selectsAll = true;
            Node inner = field;
            editor.onStep = () -> inner.text(editor.text);
            Node around = Node.of(APP, "android.widget.EditText", 0, 0, 320, 420).edit().desc("Code").text(small || what.endsWith("late") || what.equals("input") ? "Title" : what.equals("document") ? "Title\nlet a = 1\nThe end" : "let a = 1").add(inner);
            if (what.equals("input")) inner.inputType(InputType.TYPE_CLASS_TEXT);
            if (small) inner.info.setBoundsInScreen(new Rect(0, 0, 320, 100));
            around.info.setMultiLine(true);
            around.info.getExtras().putCharSequence("AccessibilityNodeInfo.chromeRole", "textField");
            around.info.getExtras().putCharSequence("AccessibilityNodeInfo.cssDisplay", "inline-block"); // so that nothing is touched
            if (what.equals("two fields")) around.add(Node.of(APP, "android.widget.EditText", 0, 400, 320, 420).edit().text("let a = 1"));
            List<String> outer = new ArrayList<>();
            shadowOf(around.info).setOnPerformActionListener((action, args) -> {
                outer.add("" + action);
                return action != AccessibilityNodeInfo.ACTION_SET_TEXT;
            });
            a.clear().app("Playground", around);
            JSONObject r = type("{\"target\":{\"desc\":\"Code\"},\"text\":\"let b = 2\"}");
            assertEquals(what + r, frame ? "ime_insert" : "", r.optString("method"));
            assertEquals(what + r, frame ? "let b = 2" : "let a = 1", editor.text);
            assertEquals(what + outer, frame, outer.isEmpty());
        }
    }

    /** Robolectric hands out copies of nodes; here the copy of a field hears of the focus when it is read anew. */
    @org.robolectric.annotation.Implements(AccessibilityNodeInfo.class)
    public static final class Live extends org.robolectric.shadows.ShadowAccessibilityNodeInfo {
        static AccessibilityNodeInfo field;
        @org.robolectric.annotation.RealObject private AccessibilityNodeInfo copy;

        @org.robolectric.annotation.Implementation
        protected boolean refresh() {
            if (!copy.isEditable()) return true;
            copy.setFocused(field.isFocused());
            Rect b = new Rect();
            field.getBoundsInScreen(b);
            copy.setBoundsInScreen(b);
            copy.getExtras().putAll(field.getExtras());
            return true;
        }
    }

    /** The formula of such a page: what is clickable there gets the touch and gives the focus to a field that nobody sees. */
    private Node formula(int top, int bottom) {
        web("", false);
        field.click().info.setFocused(false);
        // The browser gives a field without a size the rest of what it is in.
        field.info.setBoundsInScreen(new Rect(30, 120, 320, bottom));
        offscreen(true);
        Service.focused = null;
        Node row = Node.of(APP, "android.view.View", 0, top, 320, bottom).click();
        row.info.getExtras().putCharSequence("AccessibilityNodeInfo.chromeRole", "genericContainer");
        Node page = Node.of(APP, "android.webkit.WebView", 0, 0, 320, 470);
        page.info.getExtras().putCharSequence("AccessibilityNodeInfo.chromeRole", "rootWebArea");
        row.add(field);
        Live.field = field.info;
        a.clear().app("Graphs", page.add(row));
        ReflectionHelpers.setField(a.service, "currentEditor", null);
        shadowOf(a.service).getGesturesDispatched().clear();
        return row;
    }

    /** Runs the call; the first touch gives the field the focus and a keyboard's connection when it lies in row, or null for anywhere. */
    private JSONObject withTouch(String action, String params, Rect row, Runnable touched) throws Exception {
        List<org.robolectric.shadows.ShadowAccessibilityService.GestureDispatch> list = shadowOf(a.service).getGesturesDispatched();
        Thread finger = new Thread(() -> {
            try {
                while (list.isEmpty()) Thread.sleep(2);
                android.graphics.RectF at = new android.graphics.RectF();
                list.get(0).description().getStroke(0).getPath().computeBounds(at, true);
                if (row == null || row.contains((int) at.centerX(), (int) at.centerY())) touched.run();
                list.get(0).callback().onCompleted(list.get(0).description());
            } catch (InterruptedException done) {
                Thread.currentThread().interrupt();
            }
        });
        finger.start();
        try {
            return call(action, params);
        } finally {
            finger.interrupt();
            finger.join(1000);
        }
    }

    /**
     * Desmos has its own keys, and tells the browser to open no keyboard for its field: only a finger on the formula brings
     * the connection. After a focus or a click by an action not even that does.
     */
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(shadows = Live.class)
    public void aFormulaIsTouchedBeforeItIsTypedInto() throws Exception {
        for (String params : new String[] {"{\"target\":{\"editable\":true},\"text\":\"y=x^2\"}", "{\"text\":\"y=x^2\"}",
                "{\"target\":{\"editable\":true},\"text\":\"y=x^2\",\"append\":true}"}) {
            Rect at = new Rect(0, 100, 320, 180);
            formula(at.top, at.bottom);
            if (!params.contains("target")) {
                // It can have the focus since the page came up.
                field.focus();
                Service.focused = field.info;
            }
            editor = null;
            JSONObject r = withTouch("type", params, at, () -> {
                field.focus();
                Service.focused = field.info;
                session("");
                editor.onStep = () -> {
                    editor.text = "";
                    editor.start = editor.end = 0;
                };
            });
            assertEquals(r.toString(), "ime_insert", r.optString("method"));
            assertEquals("[y=x^2]", editor.steps.toString().replace("ctrl+end, ", "").replace(", ctrl+end", ""));
            assertEquals("the page has taken it", JSONObject.NULL, r.get("value_matches"));
            assertEquals("one touch", 1, shadowOf(a.service).getGesturesDispatched().size());
            assertTrue("no action before it: " + sent, sent.isEmpty());
            assertTrue(r.toString(), at.contains(r.getJSONObject("touched").getInt("x"), r.getJSONObject("touched").getInt("y")));
            assertTrue("behind what is there, not where the touch was: " + editor.steps, editor.steps.get(0).equals("ctrl+end"));

            // The next text needs none.
            sent.clear();
            r = type("{\"text\":\"+1\",\"at_cursor\":true}");
            assertEquals(r.toString(), "ime_insert", r.optString("method"));
            assertEquals(1, shadowOf(a.service).getGesturesDispatched().size());
        }
        // A click on the field goes the same way.
        for (boolean byId : new boolean[] {false, true}) {
            formula(100, 180);
            String which = "{\"editable\":true}";
            if (byId) {
                org.json.JSONArray nodes = a.service.captureScreen(new JSONObject("{\"format\":\"json\"}")).getJSONArray("nodes");
                for (int i = 0; i < nodes.length(); i++) {
                    if (nodes.getJSONObject(i).getString("class").equals("EditText")) which = "{\"node_id\":" + nodes.getJSONObject(i).getInt("node_id") + "}";
                }
            }
            JSONObject r = withTouch("click", which, null, () -> { });
            assertEquals(r.toString(), "gesture_web", r.optString("method"));
            assertTrue(r.toString(), new Rect(0, 100, 320, 180).contains(r.getInt("x"), r.getInt("y")));
            assertTrue(r.toString(), r.optBoolean("promoted_to_parent"));
            assertTrue(sent.toString(), sent.isEmpty());
        }
    }

    /** What the touch cannot reach gets no focus by an action either: after that not even a finger would do. */
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(shadows = Live.class)
    public void aFormulaUnderSomethingElseIsLeftAlone() throws Exception {
        for (boolean ownWindow : new boolean[] {false, true}) {
            Node row = formula(100, 180);
            if (ownWindow) {
                a.window(android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM, "Bubble", new Rect(0, 90, 320, 200), null);
                onTop();
            } else {
                Node over = Node.of(APP, "android.widget.Button", 0, 100, 320, 180).click().text("Accept");
                over.info.getExtras().putCharSequence("AccessibilityNodeInfo.chromeRole", "button");
                a.clear().app("Graphs", Node.of(APP, "android.webkit.WebView", 0, 0, 320, 470).add(row, over));
            }
            for (String action : new String[] {"type", "click"}) {
                JSONObject r = call(action, action.equals("type") ? "{\"target\":{\"editable\":true},\"text\":\"y=x^2\"}" : "{\"editable\":true}");
                assertEquals(r.toString(), "obscured", r.optString("error_code"));
                assertEquals(r.toString(), "not_sent", r.optString("outcome"));
                assertTrue(sent.toString(), sent.isEmpty() && shadowOf(a.service).getGesturesDispatched().isEmpty());
            }
        }
        // A bubble over the middle leaves room beside it.
        formula(100, 180);
        a.window(android.view.accessibility.AccessibilityWindowInfo.TYPE_SYSTEM, "Bubble", new Rect(120, 90, 200, 200), null);
        onTop();
        JSONObject r = withTouch("type", "{\"target\":{\"editable\":true},\"text\":\"y=x^2\"}", new Rect(200, 100, 320, 180), this::formulaTakesKeys);
        assertEquals(r.toString(), "ime_insert", r.optString("method"));
        assertTrue(sent.toString(), sent.isEmpty());
    }

    /** The window that came last is the topmost one. */
    private void onTop() {
        List<android.view.accessibility.AccessibilityWindowInfo> all = new java.util.ArrayList<>(a.service.getWindows());
        all.add(0, all.remove(all.size() - 1));
        shadowOf(a.service).setWindows(all);
    }

    private void formulaTakesKeys() {
        field.focus();
        Service.focused = field.info;
        session("");
        editor.onStep = () -> {
            editor.text = "";
            editor.start = editor.end = 0;
        };
    }

    /** Neither is told as done: what the page made of the text is not known, and an empty field says nothing about the formula. */
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(shadows = Live.class)
    public void aFormulaIsNeitherSentNorEmptiedUnseen() throws Exception {
        formula(100, 180);
        field.info.setMultiLine(false);
        field.info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER);
        JSONObject r = withTouch("type", "{\"target\":{\"editable\":true},\"text\":\"y=x^2\",\"submit\":true}", null, () -> { });
        assertEquals(r.toString(), "set_text", r.optString("method"));
        assertEquals(r.toString(), JSONObject.NULL, r.get("value_matches"));
        assertFalse(r.toString(), r.getBoolean("submit_sent"));
        assertEquals(r.toString(), "value_unverified", r.optString("submit_reason"));

        Rect at = new Rect(0, 100, 320, 180);
        formula(100, 180);
        r = withTouch("type", "{\"target\":{\"editable\":true},\"text\":\"\"}", at, this::formulaTakesKeys);
        assertEquals(r.toString(), "sent", r.optString("outcome"));
        assertEquals(r.toString(), JSONObject.NULL, r.get("value_matches"));
        assertTrue(r.toString(), r.getString("hint").contains("select_all"));
        assertFalse("the focus came by the touch: " + sent, sent.contains("action " + AccessibilityNodeInfo.ACTION_FOCUS));

        // The touch brought no keyboard, and the page takes no text otherwise either: that touch was sent.
        formula(100, 180);
        shadowOf(field.info).setOnPerformActionListener((action, args) -> action != AccessibilityNodeInfo.ACTION_SET_TEXT);
        r = withTouch("type", "{\"target\":{\"editable\":true},\"text\":\"y=x^2\"}", at, () -> { });
        assertEquals(r.toString(), "sent", r.optString("outcome"));
        assertTrue(r.toString(), r.has("error_code") && r.has("touched") && r.optString("error").contains("no text was typed"));
    }

    /**
     * A field in a card that listens to clicks, below the edge of the part of the page that scrolls: it seems to be one
     * without a place, since what holds it alone ends where it does. The card is not touched for it.
     */
    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Config(shadows = Live.class)
    public void aFieldBelowTheEdgeIsBroughtIntoView() throws Exception {
        for (boolean formula : new boolean[] {false, true}) {
            for (String action : new String[] {"type", "click"}) {
                formula(200, 400);
                field.info.setBoundsInScreen(new Rect(30, 340, 320, 400));
                Node box = page("genericContainer", 30, 340, 320, 400).add(field), row = page("genericContainer", 0, 200, 320, 400).click();
                Node list = page("genericContainer", 0, 0, 320, 300).scroll().add(row.add(box));
                a.clear().app("Shop", page("rootWebArea", 0, 0, 320, 470).add(list));
                boolean[] shown = {false};
                shadowOf(field.info).setOnPerformActionListener((what, args) -> {
                    sent.add("action " + what);
                    if (what == android.R.id.accessibilityActionShowOnScreen) {
                        shown[0] = true;
                        field.info.setBoundsInScreen(new Rect(30, 140, 320, 200));
                        box.info.setBoundsInScreen(new Rect(30, 140, 320, 200));
                        row.info.setBoundsInScreen(new Rect(0, 0, 320, 200));
                        offscreen(formula);
                    }
                    return what != AccessibilityNodeInfo.ACTION_SET_TEXT || !formula;
                });
                JSONObject r = withTouch(action, action.equals("type") ? "{\"target\":{\"editable\":true},\"text\":\"3\"}" : "{\"editable\":true}", null, () -> { });
                assertTrue(r.toString(), shown[0] && r.optBoolean("scrolled_into_view"));
                assertEquals(r.toString(), "sent", r.optString("outcome"));
                int touches = shadowOf(a.service).getGesturesDispatched().size();
                assertEquals(r.toString(), formula, r.has("touched") || r.optBoolean("promoted_to_parent"));
                assertEquals(r.toString(), formula || action.equals("click") ? 1 : 0, touches);
                if (!formula && action.equals("click")) assertTrue(r.toString(), new Rect(30, 140, 320, 200).contains(r.getInt("x"), r.getInt("y")));
                if (formula && action.equals("type")) assertTrue(r.toString(), r.optString("error").contains("no text was typed"));
            }
        }
    }

    private static Node page(String role, int l, int t, int r, int b) {
        Node n = Node.of(APP, role.equals("rootWebArea") ? "android.webkit.WebView" : "android.view.View", l, t, r, b);
        n.info.getExtras().putCharSequence("AccessibilityNodeInfo.chromeRole", role);
        return n;
    }

    /** To select what the page draws, the page has to hear of the keys: the field that catches them is empty. */
    @Test public void allOfAFormulaIsSelectedByTheKeys() throws Exception {
        for (boolean drawn : new boolean[] {true, false}) {
            formula(100, 180);
            if (!drawn) web("Hello", false);
            formulaTakesKeys();
            JSONObject r = call("key", "{\"key\":\"select_all\"}");
            assertEquals(r.toString(), "sent", r.optString("outcome"));
            assertEquals(editor.steps.toString(), drawn, editor.steps.contains("ctrl+" + KeyEvent.KEYCODE_A));
            assertEquals(editor.steps.toString(), !drawn, editor.steps.contains("select all"));
            assertEquals(r.toString(), drawn ? "ime_key" : "ime_context_action", r.optString("method"));
        }
    }

    /** Nothing is touched for a field that was only scrolled away or folded up, or in a large part of the page. */
    @Test public void otherFieldsOutOfViewGetNoTouch() throws Exception {
        for (String what : new String[] {"scrolled away", "large", "folded up", "plain", "no keyboard"}) {
            Node row = formula(100, what.equals("large") ? 400 : 180);
            if (what.equals("scrolled away")) field.info.setBoundsInScreen(new Rect(30, 700, 320, 740));
            if (what.equals("folded up")) field.info.setBoundsInScreen(new Rect(30, 120, 300, 160));
            if (what.equals("plain")) row.info.setClickable(false);
            if (what.equals("no keyboard")) {
                JSONObject r = withTouch("type", "{\"target\":{\"editable\":true},\"text\":\"y=x^2\"}", null, () -> { });
                assertEquals(1, shadowOf(a.service).getGesturesDispatched().size());
                assertEquals(r.toString(), "set_text", r.optString("method"));
                assertEquals("nobody knows what the page made of it: " + r, JSONObject.NULL, r.get("value_matches"));
                assertTrue(r.toString(), r.getString("hint").contains("at_cursor:true"));
                continue;
            }
            JSONObject r = type("{\"target\":{\"editable\":true},\"text\":\"y=x^2\"}");
            assertEquals(what + r, "sent", r.optString("outcome"));
            assertTrue(what, shadowOf(a.service).getGesturesDispatched().isEmpty());
        }
    }

    // ---------------------------------------------------------------- web pages

    @Test public void appendsToAWebDraftWithoutWritingItAgain() throws Exception {
        web(DRAFT, true);
        editor.shortBy = 2;
        JSONObject r = type("{\"text\":\"\\n\\nPS: bring  cake\",\"append\":true}");
        assertEquals(r.toString(), "sent", r.optString("outcome"));
        assertEquals("ime_insert", r.getString("method"));
        assertTrue(r.toString(), r.getBoolean("value_matches"));
        assertFalse("nothing was replaced", r.has("value_before"));
        assertEquals(DRAFT + "\n\nPS: bring  cake", editor.text);
        assertEquals("[ctrl+end, \n\nPS: bring  cake, ctrl+end]", editor.steps.toString());
        assertEquals("the next key goes to the end", editor.text.length(), editor.start);
        assertTrue(sent.toString(), sent.isEmpty());
    }

    @Test public void replacesOnePartOfAWebDraft() throws Exception {
        web(DRAFT, true);
        JSONObject r = type("{\"replace\":\"to Monday\",\"text\":\"to Friday\"}");
        assertEquals(r.toString(), "ime_insert", r.optString("method"));
        assertTrue(r.toString(), r.getBoolean("value_matches"));
        assertEquals(DRAFT.replace("Monday", "Friday"), editor.text);
        assertEquals("[select, to Friday]", editor.steps.toString());
        rich(DRAFT);
        assertTrue(type("{\"replace\":\"to Monday\",\"text\":\"to Friday\"}").getBoolean("value_matches"));
        assertEquals("the cursor goes behind the new text", "[select, Fri, select]", editor.steps.toString());
        assertEquals(editor.text.indexOf("Friday") + 6, editor.start);

        field.text(flat(editor.text));
        r = type("{\"replace\":\"\\nBen\",\"text\":\"\"}");
        assertTrue(r.toString(), r.getBoolean("value_matches"));
        assertEquals(DRAFT.replace("Monday", "Friday").replace("\nBen", ""), editor.text);
        assertTrue(sent.toString(), sent.isEmpty());

        // The tree shows these lines one below the other; the editor has blank ones between them.
        web(DRAFT, true);
        assertTrue(refused("{\"replace\":\"Monday.\\nBest\",\"text\":\"x\"}", "no_match").getString("hint").contains("one line"));
    }

    /** The end of such a text looks the same before and after. */
    @Test public void aTextThatRepeatsItselfIsOnlyThereWhenItGrew() throws Exception {
        String line = "-".repeat(60), more = "{\"text\":\"" + "-".repeat(20) + "\",\"append\":true}";
        web(line, true);
        JSONObject r = type(more);
        assertTrue(r.toString(), r.getBoolean("value_matches"));
        assertEquals("-".repeat(80), editor.text);
        for (String p : new String[] {more, "{\"text\":\"--- ---\",\"replace\":\"Total\"}"}) {
            web(line + "Total" + line, true);
            if (p == more) web(line, true);
            // The app drops what the keyboard sends.
            String held = editor.text;
            editor.onStep = () -> editor.text = held;
            r = type(p);
            assertEquals(r.toString(), "sent", r.optString("outcome"));
            assertFalse(r.toString(), r.getBoolean("value_matches"));
        }
        // Nothing to tell a part from the same text in its place.
        web(DRAFT, true);
        assertTrue(type("{\"text\":\"Monday\",\"replace\":\"Monday\"}").isNull("value_matches"));
        assertTrue("nothing to do: " + editor.steps, editor.steps.isEmpty());
        assertEquals(DRAFT, editor.text);
    }

    /** The trial: an answer put in before the signature, by naming the signature, came out with it written again as plain lines. */
    @Test public void replaceTypesOnlyWhatIsNew() throws Exception {
        String sig = "\n\n--\nSam Whitlow\nMill Lane 12";
        String[][] cases = {
                // the draft, the old part, the new one, and what is typed for it (DEL for nothing)
                {"Hi" + sig, "--\nSam Whitlow", "We take stall 14.\n\n--\nSam Whitlow", "We take stall 14.\n\n"},
                {"Hi" + sig, "Hi", "Hi Nadia,\nyes.", " Nadia,\nyes."},
                {"Hi\nBen" + sig, "Hi\nBen", "Hi\nyes\nBen", "\nyes"},
                {"see the plan" + sig, "the plan", "our plan", "our"},
                {"one two three" + sig, "one two three", "one three", "DEL"},
                {"one\ntwo\nthree" + sig, "one\ntwo\nthree", "one\nthree", "DEL"},
                {"baaad" + sig, "aaa", "aaaa", "a"},
                // A line break alone would be the Enter key.
                {"onetwo" + sig, "onetwo", "one\ntwo", "e\n"},
                {"Hi\nBen" + sig, "Hi\nBen", "Hi\n\nBen", "i\n"},
                // No half of what a person sees as one character: an accent, a syllable, a skin tone.
                {"cafe" + sig, "cafe", "cafe\u0301", "e\u0301"},
                {"\u1112\u1161\u11ab" + sig, "\u1112\u1161\u11ab", "\u1112\u1161\u11af", "\u1112\u1161\u11af"},
                {"ok \ud83d\udc4d" + sig, "ok \ud83d\udc4d", "ok \ud83d\udc4d\ud83c\udffd", "\ud83d\udc4d\ud83c\udffd"},
                {"\ud83d\ude00" + sig, "\ud83d\ude00", "\ud83d\ude01", "\ud83d\ude01"},
        };
        for (String[] c : cases) {
            // An editor that takes no cursor there, or no small selection, gets the whole part as before.
            for (int least : new int[] {0, c[1].length()}) {
                rich(c[0]);
                int start = c[0].indexOf(c[1]);
                editor.onSelect = () -> {
                    if (editor.end - editor.start < least && editor.steps.size() < 3) editor.start = editor.end = 0;
                };
                JSONObject r = type(new JSONObject().put("replace", c[1]).put("text", c[2]).toString());
                assertEquals(r.toString(), "ime_insert", r.optString("method"));
                // Nothing tells whether a line break arrived.
                assertEquals(r.toString(), EditorText.same(c[1], c[2]) ? JSONObject.NULL : true, r.get("value_matches"));
                assertEquals(c[0].replace(c[1], c[2]), editor.text);
                String typed = "";
                for (String step : editor.steps) if (!step.equals("select")) typed += step.equals("" + KeyEvent.KEYCODE_DEL) ? "DEL" : step;
                assertEquals(c[2], least == 0 ? c[3] : c[2], typed);
                assertEquals("the cursor is behind the new text", start + c[2].length(), editor.start);
                assertTrue(sent.toString(), sent.isEmpty());
            }
        }
    }

    /** Chromium presses Enter for a line break that comes alone, and a chat would send the message. */
    @Test public void neverPressesEnterForALineBreak() throws Exception {
        web(DRAFT, true);
        refused("{\"text\":\"\\n\",\"append\":true}", "append_unsupported");
        refused("{\"text\":\"\\n\",\"replace\":\"Monday\"}", "replace_unsupported");
        assertTrue(editor.steps.toString(), editor.steps.isEmpty());
    }

    /** A signature that is a picture, say: the field has no text, and a new one would remove the picture. */
    @Test public void aFieldWithOnlyAPictureIsNotEmpty() throws Exception {
        web("", true);
        field.add(Node.of(APP, "android.view.View", 0, 0, 320, 60).add(Node.of(APP, "android.widget.Image", 0, 0, 60, 60)));
        editor.text = "\ufffc";
        JSONObject r = type("{\"text\":\"Hello\",\"append\":true}");
        assertEquals(r.toString(), "ime_insert", r.optString("method"));
        assertEquals("\ufffcHello", editor.text);
    }

    /** The tree shows this field to its 10,000th character only, which stopped both before. */
    @Test public void aTextTheTreeCutsIsNoObstacle() throws Exception {
        String draft = "Dear Anna,\n\n" + "This sentence fills the draft. ".repeat(500) + "\n\nBen";
        web(draft, true);
        field.text(flat(draft).substring(0, 10_000));
        assertTrue(type("{\"text\":\" and Anna\",\"append\":true}").getBoolean("value_matches"));
        assertEquals(draft + " and Anna", editor.text);
        field.text(flat(draft).substring(0, 10_000));
        assertTrue(type("{\"text\":\"Tom\",\"replace\":\"Ben and\"}").getBoolean("value_matches"));
        assertEquals(draft.replace("Ben", "Tom Anna"), editor.text);
        refused("{\"text\":\"x\",\"replace\":\"This sentence\"}", "ambiguous_text");
        refused("{\"text\":\"x\",\"replace\":\"Peter\"}", "no_match");
    }

    @Test public void refusesWhatItCannotTypeInsteadOfSettingTheText() throws Exception {
        String append = "{\"text\":\"x\",\"append\":true}", replace = "{\"text\":\"x\",\"replace\":\"Monday\"}";
        web(DRAFT, true);
        editor.endKey = false;
        assertTrue(refused(append, "append_unsupported").getString("hint").contains("replace"));
        editor.selects = false;
        assertTrue(refused(replace, "replace_unsupported").getString("hint").contains("append:true"));
        web(DRAFT, true);
        editor.readable = false;
        refused(append, "append_unsupported");
        // The keyboard still belongs to the field next to it.
        web(DRAFT, true);
        editor.text = "Subject";
        refused(append, "append_unsupported");
        assertTrue(editor.steps.toString(), editor.steps.isEmpty());
        ReflectionHelpers.setField(a.service, "currentEditor", null);
        assertTrue(refused(append, "append_unsupported").getString("hint").contains("Click into the text"));
        refused(replace, "replace_unsupported");
        // Two windows of one app: which one the keyboard is in cannot be told.
        web(DRAFT, true);
        AccessibilityWindowInfo other = a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Other",
                new Rect(0, 470, 320, 480), Node.of(APP, "Canvas", 0, 470, 320, 480));
        assertNotNull(other);
        assertTrue(refused(append, "append_unsupported").getString("hint").contains("alone"));
        assertTrue(sent.toString(), sent.isEmpty() && editor.steps.isEmpty());
    }

    /** Another client's field beside it had the keyboard, and Android opens this one again. */
    @Test public void takesTheNextSessionWhenTheKeyboardWasAway() throws Exception {
        web(DRAFT, true);
        Editor away = editor;
        Object old = ReflectionHelpers.getField(a.service, "currentEditor");
        session(DRAFT);
        Object back = ReflectionHelpers.getField(a.service, "currentEditor");
        ReflectionHelpers.setField(a.service, "currentEditor", old);
        away.readable = false;
        away.onRead = () -> ReflectionHelpers.setField(a.service, "currentEditor", back);
        assertTrue(type("{\"text\":\" PS\",\"append\":true}").optBoolean("value_matches"));
        assertEquals(DRAFT + " PS", editor.text);
        assertTrue(away.steps.toString(), away.steps.isEmpty());

        // It can also be the right session already that does not answer yet.
        web(DRAFT, true);
        editor.readable = false;
        long until = SystemClock.uptimeMillis() + 400;
        editor.onRead = () -> editor.readable = SystemClock.uptimeMillis() > until;
        assertTrue(type("{\"text\":\" PS\",\"append\":true}").optBoolean("value_matches"));
        assertEquals(DRAFT + " PS", editor.text);
    }

    /** The next key would delete it. */
    @Test public void leavesNothingSelectedWhenItStopsHalfway() throws Exception {
        web(DRAFT, true);
        editor.onSelect = () -> ReflectionHelpers.setField(a.service, "currentEditor", null);
        refused("{\"text\":\"Friday\",\"replace\":\"Monday\"}", "replace_unsupported");
        assertEquals("[select, select]", editor.steps.toString());
        assertEquals(editor.start, editor.end);
    }

    @Test @Config(sdk = {30, 32}) public void oldAndroidRefusesBeforeTheFieldIsTouched() throws Exception {
        web(DRAFT, true);
        field.info.setFocused(false);
        refused("{\"target\":{\"editable\":true},\"text\":\"x\",\"append\":true}", "append_unsupported");
        refused("{\"target\":{\"editable\":true},\"text\":\"x\",\"replace\":\"Monday\"}", "replace_unsupported");
        assertTrue(sent.toString(), sent.isEmpty() && editor.steps.isEmpty());
    }

    @Test public void otherFieldsKeepTheirPath() throws Exception {
        String set = "[action " + AccessibilityNodeInfo.ACTION_SET_TEXT + "]";
        web("train", false);
        assertEquals("set_text", type("{\"text\":\" tickets\",\"append\":true}").optString("method"));
        assertEquals("train tickets", editor.text);
        web("", true);
        field.info.getExtras().putCharSequence("AccessibilityNodeInfo.cssDisplay", "inline-block"); // a textarea
        assertEquals("set_text", type("{\"text\":\"Hello\",\"append\":true}").optString("method"));
        assertEquals("a whole new text", set, sent.toString());
        // An editor of the page itself would not hear of it.
        int was = kind;
        kind = InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT;
        web("", true);
        Node box = field;
        editor.onStep = () -> box.text(editor.text);
        assertEquals("ime_insert", type("{\"text\":\"Hello\",\"append\":true}").optString("method"));
        assertEquals("Hello", editor.text);
        assertEquals("[]", sent.toString());
        kind = was;
        web(DRAFT, true);
        field.info.getExtras().putCharSequence("AccessibilityNodeInfo.cssDisplay", "inline-block"); // a textarea
        assertEquals("set_text", type("{\"text\":\"Hello\"}").optString("method"));
        assertEquals(set, sent.toString());
        // The same text in a field of the app itself.
        web(DRAFT, true);
        field.info.getExtras().clear();
        field.info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT);
        assertEquals("set_text", type("{\"text\":\"!\",\"append\":true}").optString("method"));
        assertTrue(editor.steps.isEmpty());
    }

    @Test public void saysWhenTheTextDidNotArrive() throws Exception {
        web(DRAFT, true);
        editor.onStep = () -> {
            editor.text = DRAFT;
            editor.start = editor.end = DRAFT.length();
        };
        JSONObject r = type("{\"text\":\"PS\",\"append\":true,\"submit\":true}");
        assertEquals(r.toString(), "sent", r.optString("outcome"));
        assertFalse(r.getBoolean("value_matches"));
        assertEquals("value_mismatch", r.getString("submit_reason"));
        // Blank lines look the same to the check whether they arrived or not.
        web(DRAFT, true);
        assertTrue(type("{\"text\":\"\\n\\n\",\"append\":true}").isNull("value_matches"));
        assertEquals(DRAFT + "\n\n", editor.text);
    }

    // ---------------------------------------------------------------- the body of a note

    private Node page;

    /** Samsung Notes: the page has the focus and is no field; the one in it shows the text of page 1. */
    private void note(String shown, String text, Node... more) {
        sent.clear();
        field = Node.of(APP, "android.widget.EditText", 0, 0, 320, 300).edit().text(shown);
        field.info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_PASTE);
        page = Node.of(APP, "android.widget.ScrollView", 0, 0, 320, 470).focus().add(field,
                Node.of(APP, "android.view.View", 0, 300, 320, 320).desc("Page 1 of 1")).add(more);
        for (Node n : new Node[] {field, page}) {
            shadowOf(n.info).setOnPerformActionListener((action, args) -> {
                sent.add("action " + action);
                return false;
            });
        }
        a.clear().app("Notes", page);
        Service.focused = page.info;
        session(text);
    }

    @Test public void typesIntoANoteAtTheCursor() throws Exception {
        note("", "");
        JSONObject r = type("{\"text\":\"Milk and eggs.\\nBread\"}");
        assertEquals(r.toString(), "sent", r.optString("outcome"));
        assertEquals("ime_insert", r.getString("method"));
        assertTrue(r.toString(), r.getBoolean("value_matches"));
        assertEquals("a word at a time, and nothing is selected", "[Milk,  and,  eggs., \nBread]", editor.steps.toString());
        assertTrue(sent.toString(), sent.isEmpty());

        // With ime_fallback it is the same call. Wherever the cursor was, also with a word selected: append is the end.
        for (int end : new int[] {0, 4, 10}) {
            note("Milk\nBread", "Milk\nBread");
            editor.start = 0;
            editor.end = end;
            r = type("{\"text\":\" and eggs\",\"append\":true,\"ime_fallback\":true,\"submit\":true}");
            assertTrue(r.toString(), r.getBoolean("value_matches"));
            assertFalse(r.getBoolean("submit_sent"));
            assertEquals("Milk\nBread and eggs", editor.text);
            assertEquals("[select,  and,  eggs]", editor.steps.toString());
            assertTrue(sent.toString(), sent.isEmpty());
        }
        note("Milk\nBread", "Milk\nBread");
        editor.selects = false;
        assertTrue(refused("{\"text\":\"Eggs\",\"append\":true}", "append_unsupported").getString("hint").contains("at_cursor:true"));
    }

    private JSONObject select(String text, Integer index) throws Exception {
        return call("key", new JSONObject().put("key", "select_text").put("text", text).put("index", index).toString());
    }

    /** One word made bold: a finger needs a long press and both handles for that. */
    @Test public void selectsOnePartOfTheText() throws Exception {
        for (boolean page : new boolean[] {true, false}) {
            String text = "Milk\nBread\nMilk";
            if (page) web(text, true);
            else note(text, text);
            a.window(android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD, "Keyboard", new android.graphics.Rect(0, 470, 320, 480),
                    Node.of("ime", "Keyboard", 0, 470, 320, 480));
            JSONObject r = select("Bread", null);
            assertEquals(r.toString(), "sent ime_select Bread", r.optString("outcome") + " " + r.optString("method") + " " + r.optString("selected"));
            assertEquals("5-10", editor.start + "-" + editor.end);
            assertEquals("nothing is typed", "[select]", editor.steps.toString());
            assertTrue(sent.toString(), sent.isEmpty());

            // Which of two is meant has to be said.
            r = select("Milk", null);
            assertEquals(r.toString(), "ambiguous_text", r.optString("error_code"));
            assertTrue(r.toString(), r.getString("hint").contains("index"));
            for (String[] no : new String[][] {{"Milk", "2"}, {"Eggs", "0"}, {"bread", null}}) {
                r = select(no[0], no[1] == null ? null : Integer.valueOf(no[1]));
                assertEquals(no[0] + r, "no_match not_sent", r.optString("error_code") + " " + r.optString("outcome"));
            }
            assertEquals("still that", "5-10", editor.start + "-" + editor.end);
            assertEquals("sent", select("Milk", 1).getString("outcome"));
            assertEquals("11-15", editor.start + "-" + editor.end);
            assertEquals("sent", call("key", "{\"key\":\"backspace\"}").getString("outcome"));
            assertEquals("Milk\nBread\n", editor.text);
        }
        web("Milk\nBread", true);
        editor.selects = false;
        JSONObject r = select("Bread", null);
        assertEquals(r.toString(), "unsupported not_sent", r.optString("error_code") + " " + r.optString("outcome"));
        // The keyboard is still in another field of the same app.
        web("Milk\nBread", true);
        editor.text = "Dear Bread";
        r = select("Bread", null);
        assertEquals(r.toString(), "not_sent", r.optString("outcome"));
        assertEquals("[]", editor.steps.toString());
    }

    /** Mail and web editors put spaces that do not break into a text, and nobody sees which ones they are. */
    @Test public void allSpacesAreTheSameWhenAPartIsSelected() throws Exception {
        String text = "the\u00a0plan is good, the plan is bad";
        web(text, true);
        assertEquals("ambiguous_text", select("the plan", null).optString("error_code"));
        assertEquals("sent", select("the plan", 0).optString("outcome"));
        assertEquals("0-8", editor.start + "-" + editor.end);
        assertEquals("sent", select("the plan", 1).optString("outcome"));
        assertEquals("18-26", editor.start + "-" + editor.end);
    }

    /** The next text typed would take the place of what stays selected. */
    @Test public void whatWasNotSelectedForSureIsNotLeftSelected() throws Exception {
        note(DRAFT, DRAFT);
        a.window(android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD, "Keyboard", new android.graphics.Rect(0, 470, 320, 480),
                Node.of("ime", "Keyboard", 0, 470, 320, 480));
        // The app opens something over its note as soon as a word is selected.
        editor.onSelect = () -> {
            if (editor.start == editor.end || editor.steps.size() > 1) return;
            a.window(android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION, "Popup", new android.graphics.Rect(40, 60, 280, 100),
                    Node.of(APP, "View", 40, 60, 280, 100).add(Node.of(APP, "ImageButton", 40, 60, 120, 100).click()));
        };
        JSONObject r = select("Monday", null);
        assertFalse(r.toString(), "sent".equals(r.optString("outcome")));
        assertEquals(r + " " + editor.steps, editor.start, editor.end);
    }

    @Test public void onlySelectTextTakesAText() throws Exception {
        web("Milk\nBread", true);
        for (String p : new String[] {"\"key\":\"select_text\"", "\"key\":\"select_text\",\"text\":\"\"", "\"key\":\"backspace\",\"text\":\"Bread\"",
                "\"key\":\"backspace\",\"index\":0", "\"key\":\"select_text\",\"text\":\"Bread\",\"repeat\":2"}) {
            JSONObject r = call("key", "{" + p + "}");
            assertEquals(p + r, "invalid_args not_sent", r.optString("error_code") + " " + r.optString("outcome"));
        }
        assertEquals("[]", editor.steps.toString());
    }

    /** What goes on to page 2 is in the editor, but not in the tree, and an agent that reads only this types it twice. */
    @Test public void saysThatTheTreeShowsOnlyTheFirstPageOfANote() throws Exception {
        for (boolean hidden : new boolean[] {true, false}) {
            if (hidden) note("Milk\nBread", "Milk\nBread");
            else web("Milk\nBread", true);
            if (!hidden) editor.onStep = () -> field.text(editor.text);
            JSONObject r = type("{\"text\":\" and eggs\",\"append\":true}");
            assertTrue(r.toString(), r.getBoolean("value_matches"));
            assertEquals(r.toString(), hidden, r.optString("hint").contains("only the first page of a note"));
        }
    }

    /** The rest of the note, its pictures and its formatting are not touched. */
    @Test public void changesOnePartOfANote() throws Exception {
        String text = "Shopping\nMilk and eggs\nBread";
        note(text, text);
        JSONObject r = type("{\"text\":\"Milk, butter and two eggs\",\"replace\":\"Milk and eggs\"}");
        assertTrue(r.toString(), r.getBoolean("value_matches"));
        assertEquals("ime_insert", r.getString("method"));
        assertEquals("Shopping\nMilk, butter and two eggs\nBread", editor.text);
        assertEquals("[select, ,,  butter,  and,  two, select]", editor.steps.toString());
        assertTrue(sent.toString(), sent.isEmpty());
        note(text, text);
        assertTrue(type("{\"text\":\"\",\"replace\":\" and eggs\"}").getBoolean("value_matches"));
        assertEquals("Shopping\nMilk\nBread", editor.text);
        note(text, text);
        editor.selects = false;
        refused("{\"text\":\"Tea\",\"replace\":\"Milk\"}", "replace_unsupported");
        refused("{\"text\":\"Tea\",\"replace\":\"Coffee\"}", "no_match");
    }

    /** A new note as long as nobody has tapped into it: the field has the focus itself, and a long piece is a paste there, too. */
    private void newNote(String text) {
        note(text, text);
        field.focus();
        page = field;
        a.clear().app("Notes", Node.of(APP, "android.widget.ScrollView", 0, 0, 320, 470).add(field));
        Service.focused = field.info;
        editor.offset = 0;
    }

    @Test public void aNewNoteIsNotWrittenAgain() throws Exception {
        newNote("");
        assertTrue(type("{\"text\":\"Milk and eggs\"}").getBoolean("value_matches"));
        assertEquals("[Milk,  and,  eggs]", editor.steps.toString());

        newNote("Milk\nBread");
        JSONObject r = type("{\"text\":\"\\nEggs and tea\",\"append\":true}");
        assertTrue(r.toString(), r.getBoolean("value_matches"));
        assertEquals("ime_insert", r.getString("method"));
        assertEquals("[select, \nEggs,  and,  tea]", editor.steps.toString());
        assertEquals("Milk\nBread\nEggs and tea", editor.text);

        newNote("Milk\nBread");
        assertTrue(type("{\"text\":\"Rolls\",\"replace\":\"Bread\"}").getBoolean("value_matches"));
        assertEquals("[select, Rolls]", editor.steps.toString());
        assertEquals("Milk\nRolls", editor.text);

        // Only taken out.
        newNote("Milk and eggs\nBread");
        assertTrue(type("{\"text\":\"\",\"replace\":\" and eggs\"}").getBoolean("value_matches"));
        assertFalse(editor.steps.toString(), editor.steps.contains("select all"));
        assertEquals("Milk\nBread", editor.text);

        newNote("Milk\nBread");
        editor.start = editor.end = 4;
        assertTrue(type("{\"text\":\" and eggs\",\"at_cursor\":true}").getBoolean("value_matches"));
        assertEquals("[ and,  eggs]", editor.steps.toString());

        // All of it: the same as in any field, but typed in words as well.
        newNote("Milk\nBread");
        editor.selectsAll = true;
        r = type("{\"text\":\"Tea and rolls\"}");
        assertEquals(r.toString(), "sent", r.optString("outcome"));
        assertEquals("Tea and rolls", editor.text);
        assertEquals("[select all, Tea,  and,  rolls]", editor.steps.toString());

        newNote("Milk\nBread");
        editor.selects = false;
        refused("{\"text\":\"Eggs\",\"append\":true}", "append_unsupported");
        refused("{\"text\":\"Rolls\",\"replace\":\"Bread\"}", "replace_unsupported");
    }

    @Test public void takesTheNotesFieldByItsIdToo() throws Exception {
        note("Milk", "Milk");
        editor.start = editor.end = 4;
        JSONObject screen = a.service.captureScreen(new JSONObject("{\"format\":\"json\"}"));
        int id = 0;
        for (int i = 0; i < screen.getJSONArray("nodes").length(); i++) {
            JSONObject n = screen.getJSONArray("nodes").getJSONObject(i);
            if (n.optBoolean("editable")) id = n.getInt("node_id");
        }
        JSONObject r = type("{\"node_id\":" + id + ",\"text\":\" and eggs\",\"append\":true}");
        assertEquals(r.toString(), "ime_insert", r.optString("method"));
        assertEquals("Milk and eggs", editor.text);
        assertTrue("the focus and the cursor are left alone: " + sent, sent.isEmpty());
    }

    @Test public void neverReplacesAllThatIsInANote() throws Exception {
        note("Milk", "Milk");
        assertTrue(refused("{\"text\":\"Bread\"}", "replace_unsupported").getString("hint").contains("at_cursor:true"));
        refused("{\"text\":\"Bread\",\"ime_fallback\":true}", "replace_unsupported");
        editor.start = 0;
        assertTrue(refused("{\"text\":\"Bread\",\"at_cursor\":true}", "unknown_selection").getString("hint").contains("backspace"));
        // The keyboard is still in the title.
        note("Milk", "Shopping");
        refused("{\"text\":\"Bread\",\"append\":true}", "append_unsupported");
        refused("{\"text\":\"Bread\",\"replace\":\"Milk\"}", "replace_unsupported");
        note("", "Shopping");
        refused("{\"text\":\"Bread\"}", "set_text_failed");
        assertTrue(editor.steps.toString(), editor.steps.isEmpty());
    }

    /** The body named by its id while the title has the focus: the click opens the note, but not where the text should go. */
    @Test public void aNoteTheClickOpened() throws Exception {
        for (String text : new String[] {"", "Milk"}) {
            note(text, text);
            Service.focused = null;
            field = Node.of(APP, "android.widget.EditText", 0, 0, 320, 300).edit().text(text);
            Node root = Node.of(APP, "android.widget.ScrollView", 0, 0, 320, 470).add(field);
            shadowOf(field.info).setOnPerformActionListener((action, args) -> {
                sent.add("action " + action);
                if (action != AccessibilityNodeInfo.ACTION_CLICK) return true;
                long late = SystemClock.uptimeMillis() + 600;
                new Thread(() -> {
                    while (SystemClock.uptimeMillis() < late) Thread.yield();
                    Service.focused = root.focus().info;
                }).start();
                return true;
            });
            a.clear().app("Notes", root);
            Object session = ReflectionHelpers.getField(a.service, "currentEditor");
            ReflectionHelpers.setField(a.service, "currentEditor", null);
            new Thread(() -> {
                while (Service.focused == null) Thread.yield();
                ReflectionHelpers.setField(a.service, "currentEditor", session);
            }).start();
            String params = "{\"target\":{\"editable\":true},\"text\":\"Bread\",\"append\":true}";
            JSONObject r = type(params);
            assertEquals(r.toString(), "ime_insert", r.optString("method"));
            assertEquals("not where the click left the cursor", text + "Bread", editor.text);
        }
    }

    /** A Flutter page with one field looks like a note until somebody taps the field, but the keyboard is not in it yet. */
    @Test public void aFlutterFieldIsNoNote() throws Exception {
        String on = "\"target\":{\"editable\":true},\"text\":\"cats\"";
        String[][] calls = {{"{" + on + "}", "cats"}, {"{" + on + ",\"append\":true}", "dogscats"}, {"{" + on + ",\"replace\":\"dogs\"}", "cats"}};
        for (String[] c : calls) {
            note("dogs", "");
            ReflectionHelpers.setField(a.service, "currentEditor", null);
            shadowOf(field.info).setOnPerformActionListener((action, args) -> {
                sent.add("action " + action);
                if (action == AccessibilityNodeInfo.ACTION_CLICK) {
                    field.focus().info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT);
                    Service.focused = field.info;
                } else if (action == AccessibilityNodeInfo.ACTION_SET_TEXT) {
                    field.text(args.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE).toString());
                } else {
                    return false;
                }
                return true;
            });
            // Without a target it is not known that this field is meant.
            JSONObject r = type("{\"text\":\"cats\",\"append\":true}");
            assertEquals(r.toString(), "no_focused_field", r.optString("error_code"));
            assertEquals(1, r.getJSONArray("candidates").length());
            assertTrue(sent.toString(), sent.isEmpty());
            r = type(c[0]);
            assertEquals(c[0] + r, "set_text", r.optString("method"));
            assertEquals(c[1], field.info.getText().toString());
        }
    }

    /**
     * Beside another client the look for the keyboard takes the focus from that client's window. Typing without a target
     * does so once, however long it goes on looking for the field, and also when the page comes a moment later.
     */
    @Test public void theFocusIsFetchedOnceForAPageThatMayBeANote() throws Exception {
        for (String c : new String[] {"flutter", "flutter, no input before", "note", "note that comes late"}) {
            ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(5000));
            Node button = Node.of(APP, "android.widget.Button", 0, 320, 100, 380).click().text("New");
            note("", "", button);
            shadowOf(button.info).setOnPerformActionListener((action, args) -> true);
            Object session = ReflectionHelpers.getField(a.service, "currentEditor");
            ReflectionHelpers.setField(a.service, "currentEditor", null);
            a.clear();
            AccessibilityWindowInfo other = a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Chat", new Rect(160, 0, 320, 470),
                    Node.of("com.example.chat", "android.widget.EditText", 160, 0, 320, 470).edit().focus().text("b"));
            AccessibilityWindowInfo own = a.app("Notes", page);
            shadowOf(own).setBoundsInScreen(new Rect(0, 0, 160, 470));
            Runnable theirs = () -> {
                shadowOf(own).setFocused(false);
                shadowOf(other).setFocused(true);
            };
            List<Thread> threads = new ArrayList<>();
            int[] fetched = {0};
            shadowOf(page.info).setOnPerformActionListener((action, args) -> {
                if (action != AccessibilityNodeInfo.ACTION_FOCUS) return false;
                fetched[0]++;
                shadowOf(other).setFocused(false);
                shadowOf(own).setFocused(true);
                if (c.startsWith("note")) ReflectionHelpers.setField(a.service, "currentEditor", session);
                else threads.add(later(900, theirs)); // the other client goes on
                return true;
            });
            String win = ",\"window\":" + own.getId();
            if (!c.endsWith("before")) assertEquals("sent", call("click", "{\"text\":\"New\",\"settle\":\"none\"" + win + "}").optString("outcome"));
            theirs.run();
            if (c.endsWith("late")) {
                Service.focused = null;
                threads.add(later(300, () -> Service.focused = page.info));
            }
            long at = SystemClock.uptimeMillis();
            JSONObject r = call("type", "{\"text\":\"shoes\"" + win + "}");
            long took = SystemClock.uptimeMillis() - at;
            for (Thread t : threads) t.join(5000);
            assertEquals(c + r, c.startsWith("note") ? "" : "no_focused_field", r.optString("error_code"));
            assertEquals(c, 1, fetched[0]);
            if (c.startsWith("note")) assertEquals("shoes", editor.text);
            else assertTrue(c + " took " + took, took < 4000);
        }
    }

    private static Thread later(int ms, Runnable what) {
        long at = SystemClock.uptimeMillis() + ms;
        Thread t = new Thread(() -> {
            while (SystemClock.uptimeMillis() < at) Thread.yield();
            what.run();
        });
        t.start();
        return t;
    }

    /** Chat pages draw their placeholder as text of the field, and the click that opens the keyboard changes nothing there. */
    @Test public void saysWhenTheTextMayBeAPlaceholder() throws Exception {
        web("", true);
        field.text("Ask anything");
        assertTrue(refused("{\"text\":\"Hi\",\"append\":true}", "append_unsupported").getString("hint").contains("placeholder"));
        assertTrue(editor.steps.toString(), editor.steps.isEmpty());
    }

    /** A page can call its editor a field with one line and still put paragraphs in it. */
    @Test public void aFieldWithLineBreaksHasSeveralLines() throws Exception {
        web(DRAFT, false);
        assertEquals("ime_insert", type("{\"text\":\" PS\",\"append\":true}").optString("method"));
        assertEquals(DRAFT + " PS", editor.text);
    }

    /** Samsung Notes breaks the line after what it takes for a paste. */
    @Test public void aLineBreakTheNoteAddsIsNoMismatch() throws Exception {
        note("Milk", "Milk");
        editor.start = editor.end = 4;
        editor.onStep = () -> {
            editor.text = editor.text.substring(0, editor.start) + "\n" + editor.text.substring(editor.start);
            editor.start = ++editor.end;
        };
        assertTrue(type("{\"text\":\" eggs\",\"append\":true}").getBoolean("value_matches"));
    }

    @Test public void aPauseInTheMiddleSaysThatAPartWasTyped() throws Exception {
        note("", "");
        editor.onStep = () -> TestApp.prefs().edit().putBoolean(Prefs.KEY_PAUSED, true).commit();
        JSONObject r = type("{\"text\":\"Milk and eggs\"}");
        assertEquals(r.toString(), "paused", r.optString("error_code"));
        assertEquals("unknown", r.getString("outcome"));
        assertEquals("Milk", editor.text);
    }

    @Test public void onlyThisShapeIsANote() throws Exception {
        // Two fields: which one the keyboard would reach is not known.
        note("", "", Node.of(APP, "android.widget.EditText", 0, 320, 320, 400).edit());
        refused("{\"text\":\"x\",\"ime_fallback\":true}", "no_focused_field");
        // One that takes ACTION_SET_TEXT is no note.
        note("", "");
        field.info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT);
        refused("{\"text\":\"x\"}", "no_focused_field");
        // Nothing has the focus.
        note("", "");
        Service.focused = null;
        ReflectionHelpers.callInstanceMethod(page.info, "setSealed", ReflectionHelpers.ClassParameter.from(boolean.class, true));
        refused("{\"text\":\"x\"}", "no_focused_field");
        assertTrue(sent.toString(), sent.isEmpty() && editor.steps.isEmpty());
    }

    @Test public void aNoteTakesAtCursorToo() throws Exception {
        note("Milk\nBread", "Milk\nBread");
        editor.start = editor.end = 4;
        JSONObject r = type("{\"text\":\" and eggs\",\"at_cursor\":true,\"submit\":true}");
        assertTrue(r.toString(), r.getBoolean("value_matches"));
        assertEquals("[ and,  eggs]", editor.steps.toString());
        assertEquals("Milk and eggs\nBread", editor.text);
        assertEquals("no_ime_action", r.getString("submit_reason"));
        assertEquals("EditText", r.getJSONObject("field").getString("class"));
    }

    // ---------------------------------------------------------------- at the cursor of any other field

    private static final String REPLY = "\n-- \nJonas\n\nNadia wrote:\nDear all,\n\nplease send me your list.";

    /** A field of the app itself; the keyboard's connection knows where its text starts. */
    private void own(String text) {
        web(text, true);
        field.info.getExtras().clear();
        field.info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT);
        field.text(text);
        editor.offset = 0;
    }

    /** The answer above signature and quoted mail, typed in two calls. */
    @Test public void typesWhereTheClickPutTheCursor() throws Exception {
        for (boolean web : new boolean[] {true, false}) {
            if (web) web(REPLY, true);
            else own(REPLY);
            editor.start = editor.end = 0;
            // Chromium counts the line break that makes a new paragraph once.
            editor.shortBy = web ? 1 : 0;
            JSONObject r = type("{\"text\":\"Hello Nadia,\\n\\nwe take stall 14.\",\"at_cursor\":true}");
            assertEquals(r.toString(), "sent", r.optString("outcome"));
            assertEquals("ime_insert", r.getString("method"));
            assertTrue(r.toString(), r.getBoolean("value_matches"));
            assertFalse(r.has("value_before"));
            assertEquals("Hello Nadia,\n\nwe take stall 14." + REPLY, editor.text);
            assertEquals(web ? "[Hello Nadia,\n\nwe take stall 14., select]" : "[Hello Nadia,\n\nwe take stall 14.]", editor.steps.toString());
            field.text(web ? flat(editor.text) : editor.text);
            r = type("{\"text\":\" We arrive at 7:30.\",\"at_cursor\":true}");
            assertTrue(r.toString(), r.getBoolean("value_matches"));
            assertEquals("the second one follows the first", "Hello Nadia,\n\nwe take stall 14. We arrive at 7:30." + REPLY, editor.text);
            assertTrue("only the new text goes out: " + sent, sent.isEmpty());
        }
    }

    /** Before a mention, Chromium ends new lines with a break of its own; behind that the keyboard loses the field. */
    @Test public void goesOnRightBehindTheText() throws Exception {
        web("Hello @Anna, see you.", true);
        editor.start = editor.end = 6;
        editor.shortBy = 1;
        editor.extra = "\n";
        assertTrue(type("{\"text\":\"one\\ntwo\",\"at_cursor\":true}").getBoolean("value_matches"));
        field.text(flat(editor.text));
        assertTrue(type("{\"text\":\" three\",\"at_cursor\":true}").getBoolean("value_matches"));
        assertEquals("Hello one\ntwo three\n@Anna, see you.", editor.text);
        // A line break at the end of the text is wanted.
        editor.extra = "";
        field.text(flat(editor.text));
        assertTrue(type("{\"text\":\".\\n\",\"at_cursor\":true}").getBoolean("value_matches"));
        field.text(flat(editor.text));
        assertTrue(type("{\"text\":\"four\",\"at_cursor\":true}").getBoolean("value_matches"));
        assertEquals("Hello one\ntwo three.\nfour\n@Anna, see you.", editor.text);
    }

    /** The first 500 characters show neither the place nor what is around it. */
    @Test public void theAnswerShowsThePlace() throws Exception {
        String draft = "This sentence fills the draft.\n\n".repeat(60) + "Best regards\nBen\n\n" + "And this one the mail below. ".repeat(40);
        int at = draft.indexOf("Best regards");
        web(draft, true);
        editor.start = editor.end = at;
        editor.onStep = () -> field.text(flat(editor.text));
        JSONObject r = type("{\"text\":\"See you there.\\n\",\"at_cursor\":true}");
        assertTrue(r.toString(), r.getBoolean("value_matches"));
        String value = r.getString("value");
        assertTrue(value, value.contains("draft.\nSee you there.\nBest regards\nBen\nAnd this") && value.startsWith("…") && value.endsWith("…"));
        assertTrue(value.length() + "", value.indexOf("See you") < 120 && value.length() <= 502);
        assertEquals(flat(editor.text).length(), r.getInt("value_length"));

        r = type("{\"text\":\" PS\",\"append\":true}");
        assertTrue(r.toString(), r.getString("value").endsWith("the mail below. PS"));
        r = type("{\"text\":\"Kind regards\",\"replace\":\"Best regards\"}");
        assertTrue(r.toString(), r.getString("value").contains("See you there.\nKind regards\nBen"));

        // It did not arrive: all as before.
        editor.onStep = () -> { };
        editor.text = draft;
        field.text(flat(draft));
        editor.start = editor.end = at;
        editor.onRead = () -> editor.text = draft;
        r = type("{\"text\":\"Hello\",\"at_cursor\":true}");
        assertFalse(r.toString(), r.getBoolean("value_matches"));
        assertTrue(r.getString("value").startsWith("This sentence"));
    }

    @Test public void aSelectionIsNeverOverwritten() throws Exception {
        web(DRAFT, true);
        editor.start = 5;
        editor.end = 9;
        refused("{\"text\":\"Ben\",\"at_cursor\":true}", "unknown_selection");
        assertTrue(editor.steps.toString(), editor.steps.isEmpty());
    }

    @Test public void atCursorSaysWhyItDoesNotGo() throws Exception {
        String here = "{\"text\":\"x\",\"at_cursor\":true}";
        web(DRAFT, true);
        for (String with : new String[] {"\"append\":true", "\"replace\":\"Monday\"", "\"node_id\":7", "\"target\":\"Mail\"", "\"ime_fallback\":true"}) {
            refused("{\"text\":\"x\",\"at_cursor\":true," + with + "}", "invalid_args");
        }
        refused("{\"submit\":true,\"at_cursor\":true}", "invalid_args");
        // Nothing would go out, and the answer would still say sent.
        refused("{\"text\":\"\",\"at_cursor\":true}", "invalid_args");
        // A page takes a line break that comes alone for the Enter key.
        assertTrue(refused("{\"text\":\"\\n\",\"at_cursor\":true}", "at_cursor_unsupported").getString("hint").contains("phone_key enter"));
        // The keyboard is still in the field next to it, or gives nothing.
        editor.text = "Subject";
        assertTrue(refused(here, "at_cursor_unsupported").getString("hint").contains("Click"));
        editor.readable = false;
        refused(here, "at_cursor_unsupported");
        // A chat page's placeholder, drawn as text of the field.
        web("", true);
        field.text("Ask anything");
        assertTrue(refused(here, "at_cursor_unsupported").getString("hint").contains("placeholder"));
        // No field has the focus: the tree's candidates are no way out, a click is.
        web(DRAFT, true);
        field.info.setFocused(false);
        Service.focused = null;
        ReflectionHelpers.callInstanceMethod(field.info, "setSealed", ReflectionHelpers.ClassParameter.from(boolean.class, true));
        assertTrue(refused(here, "no_focused_field").getString("hint").contains("Click the place"));
        web("hunter2", false);
        field.password();
        refused(here, "at_cursor_unsupported");
        // Two windows of one app.
        web(DRAFT, true);
        a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Other", new Rect(0, 470, 320, 480), Node.of(APP, "Canvas", 0, 470, 320, 480));
        assertTrue(refused(here, "at_cursor_unsupported").getString("hint").contains("alone"));
        assertTrue(sent.toString(), sent.isEmpty() && editor.steps.isEmpty());
    }

    @Test @Config(sdk = {30, 32}) public void atCursorNeedsAndroid13() throws Exception {
        own(DRAFT);
        JSONObject r = refused("{\"text\":\"x\",\"at_cursor\":true}", "at_cursor_unsupported");
        assertTrue(r.toString(), r.getString("hint").contains("Android 13"));
        assertTrue(sent.toString(), sent.isEmpty() && editor.steps.isEmpty());
    }

    /** The IME action of a search field runs after at_cursor as after any other text that is right. */
    @Test public void submitsAfterTypingAtTheCursor() throws Exception {
        for (boolean arrives : new boolean[] {true, false}) {
            own("train to Berlin");
            field.info.setMultiLine(false);
            EditorInfo info = new EditorInfo();
            info.packageName = APP;
            info.inputType = InputType.TYPE_CLASS_TEXT;
            info.imeOptions = EditorInfo.IME_ACTION_SEARCH;
            ReflectionHelpers.setField(a.service, "currentEditor", new ImeEditor(info, () -> InputPauseGuard.beforeInput(a.service), editor));
            editor.start = editor.end = 5;
            if (!arrives) editor.onStep = () -> editor.text = "train to Berlin";
            JSONObject r = type("{\"text\":\" tickets\",\"at_cursor\":true,\"submit\":true}");
            assertEquals(r.toString(), arrives, r.getBoolean("value_matches"));
            assertEquals(arrives, r.getBoolean("submit_sent"));
            assertEquals(arrives, editor.steps.contains("submit"));
            if (arrives) assertEquals("train tickets to Berlin", editor.text);
            else assertEquals("value_mismatch", r.getString("submit_reason"));
        }
    }

    /** Digits only, such as a phone number: the connection is no text editor, and takes text all the same. */
    @Test public void aFieldForNumbersTakesItToo() throws Exception {
        own("0555 0142");
        EditorInfo info = new EditorInfo();
        info.packageName = APP;
        info.inputType = InputType.TYPE_CLASS_PHONE;
        ReflectionHelpers.setField(a.service, "currentEditor", new ImeEditor(info, () -> InputPauseGuard.beforeInput(a.service), editor));
        editor.start = editor.end = 4;
        assertTrue(type("{\"text\":\" 77\",\"at_cursor\":true}").getBoolean("value_matches"));
        assertEquals("0555 77 0142", editor.text);
    }

    /** The text is in; only the key that takes the cursor to its end is stopped. */
    @Test public void aPauseAfterTheTextLeavesItSent() throws Exception {
        for (String how : new String[] {"append", "at_cursor"}) {
            web(DRAFT, true);
            editor.shortBy = 1;
            editor.onStep = () -> TestApp.prefs().edit().putBoolean(Prefs.KEY_PAUSED, true).commit();
            JSONObject r = type("{\"text\":\"\\n\\nPS\",\"" + how + "\":true}");
            TestApp.prefs().edit().putBoolean(Prefs.KEY_PAUSED, false).commit();
            assertTrue(editor.text, editor.text.contains("PS"));
            assertEquals(r.toString(), "paused", r.optString("error_code"));
            assertEquals(r.toString(), "sent", r.optString("outcome"));
        }
    }

    /** The caller named no field, so the answer does; what it holds is in value. */
    @Test public void namesTheFieldThatGotTheText() throws Exception {
        web("", false);
        field.desc("Bcc").id("com.example.mail:id/bcc");
        JSONObject r = type("{\"text\":\"We\"}"), f = r.getJSONObject("field");
        assertEquals(r.toString(), "Bcc", f.getString("desc"));
        assertEquals("bcc", f.getString("res_id"));
        assertTrue(f.has("bounds") && !f.has("text") && !f.has("node_id"));
        assertFalse(type("{\"target\":{\"desc\":\"Bcc\"},\"text\":\"We\"}").has("field"));
        web(DRAFT, true);
        field.hint("Message");
        f = type("{\"text\":\"We\",\"append\":true}").getJSONObject("field");
        assertEquals("a filled field shows no hint, but it is its name", "Message", f.optString("hint"));
        assertFalse(f.toString(), f.has("text"));
        web("hunter2", false);
        field.password().desc("Password");
        r = type("{\"text\":\"hunter3\"}");
        assertTrue(r.toString(), r.getJSONObject("field").getBoolean("password"));
        assertFalse(r.toString(), r.toString().contains("hunter"));
    }

    private void keyboard() {
        a.window(AccessibilityWindowInfo.TYPE_INPUT_METHOD, "Keyboard", new Rect(0, 470, 320, 480), Node.of("ime", "Keyboard", 0, 470, 320, 480));
    }

    private void offscreen(boolean is) {
        field.info.getExtras().putBoolean("AccessibilityNodeInfo.offscreen", is);
    }

    /** CodeMirror 5 or a terminal: the click has put the focus into the field that only catches the keys, and at_cursor types there. */
    @Test public void atCursorIntoAFieldThatOnlyCatchesKeys() throws Exception {
        web("", true);
        offscreen(true);
        editor.onStep = () -> {
            editor.text = "";
            editor.start = editor.end = 0;
        };
        JSONObject r = type("{\"text\":\"print(1)\",\"at_cursor\":true}");
        assertEquals(r.toString(), "sent", r.optString("outcome"));
        assertEquals("[print(1)]", editor.steps.toString());
        assertEquals("the page has taken it, so this is no mismatch: " + r, JSONObject.NULL, r.get("value_matches"));
        assertTrue(r.toString(), r.optString("hint").contains("phone_screenshot"));
    }

    /** The same field that keeps the text is as before, and so is one with a place. */
    @Test public void atCursorElsewhereIsAsBefore() throws Exception {
        web("", true);
        editor.onStep = () -> editor.text = "";
        JSONObject r = type("{\"text\":\"print(1)\",\"at_cursor\":true}");
        assertEquals(r.toString(), false, r.get("value_matches"));
    }

    /** A form in a scrolling dialog: the page scrolls to the field once it has the focus, and Android hears of that a moment later. */
    @Test public void anOrdinaryFieldThatWasOutOfViewIsNoCanvas() throws Exception {
        web("", false);
        field.info.setFocused(false);
        offscreen(true);
        Service.focused = null;
        Object session = ReflectionHelpers.getField(a.service, "currentEditor");
        ReflectionHelpers.setField(a.service, "currentEditor", null);
        shadowOf(field.info).setOnPerformActionListener((action, args) -> {
            sent.add("action " + action);
            if (action == AccessibilityNodeInfo.ACTION_FOCUS) {
                field.focus();
                Service.focused = field.info;
                ReflectionHelpers.setField(a.service, "currentEditor", session);
            }
            return true;
        });
        editor.onStep = () -> {
            offscreen(false);
            field.text(editor.text);
        };
        JSONObject r = type("{\"target\":{\"editable\":true},\"text\":\"Berlin\"}");
        assertEquals("Berlin", r.optString("value"));
        assertFalse(r.toString(), r.optString("hint").contains("draws"));
    }

    /** Page 2 of a note: the page has the focus and the tree shows no field. A long piece is a paste there, with a new line behind it. */
    @Test public void atCursorOnPageTwoOfANote() throws Exception {
        a.clear();
        keyboard();
        Node page = Node.of(APP, "android.widget.ScrollView", 0, 0, 320, 470).focus().add(Node.of(APP, "android.view.View", 0, 300, 320, 320).desc("Page 2 of 2"));
        a.app("Notes", page);
        Service.focused = page.info;
        session("Milk\nBread");
        editor.offset = 0;
        editor.start = editor.end = 4;
        editor.onStep = () -> {
            if (editor.steps.get(editor.steps.size() - 1).length() <= 20) return;
            editor.text = editor.text.substring(0, editor.start) + "\n" + editor.text.substring(editor.start);
            editor.start = ++editor.end;
        };
        JSONObject r = type("{\"text\":\" and eggs, butter and rolls\",\"at_cursor\":true}");
        assertEquals(r.toString(), "sent", r.optString("outcome"));
        r = type("{\"text\":\" for ten\",\"at_cursor\":true}");
        assertEquals("Milk and eggs, butter and rolls for ten\nBread", editor.text);
    }

    /** Split screen: the keyboard is in a field of the browser, which its own half shows, and the call names the other half. */
    @Test public void theKeyboardOfTheOtherHalfIsNoHiddenEditor() throws Exception {
        String notes = "com.example.chat";
        a.clear();
        keyboard();
        Node there = Node.of(APP, "android.widget.EditText", 0, 10, 150, 60).edit().focus().text("query");
        AccessibilityWindowInfo browser = a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Browser", new Rect(0, 0, 155, 470), there);
        shadowOf(browser).setActive(true);
        shadowOf(browser).setFocused(true);
        shadowOf(a.service).setRootInActiveWindow(there.info);
        Service.focused = there.info;
        Node chat = Node.of(notes, "FrameLayout", 165, 0, 320, 470).add(Node.of(notes, "android.widget.EditText", 165, 400, 320, 460).edit().hint("Message"));
        a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Chat", new Rect(165, 0, 320, 470), chat);
        ReflectionHelpers.callInstanceMethod(chat.info, "setSealed", ReflectionHelpers.ClassParameter.from(boolean.class, true));
        EditorInfo info = new EditorInfo();
        info.packageName = APP;
        info.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT;
        editor = new Editor("query");
        ReflectionHelpers.setField(a.service, "currentEditor", new ImeEditor(info, editor));
        JSONObject r = type("{\"window\":\"" + notes + "\",\"text\":\"On my way\"}");
        r.remove("screen");
        JSONObject next = type("{\"window\":\"" + notes + "\",\"text\":\"On my way\",\"at_cursor\":true}");
        next.remove("screen");
        String told = r + "\n  as the hint says: " + next;
        next = type("{\"text\":\"On my way\",\"at_cursor\":true}");
        next.remove("screen");
        told += "\n  the same without window: " + next + "\n  text of the browser's field: " + editor.text;
        assertEquals(told, "no_focused_field", r.optString("error_code"));
        assertFalse(told, r.getString("hint").contains("at_cursor"));
    }

    /** A page takes a new text a moment later. "12 Mill Lane" in the field for the house number becomes "12". */
    @Test public void theOldTextWithTheSameNumberIsNotTheNewOne() throws Exception {
        web("12 Mill Lane", false);
        shadowOf(field.info).setOnPerformActionListener((action, args) -> {
            if (action != AccessibilityNodeInfo.ACTION_SET_TEXT) return true;
            String s = args.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE).toString();
            long late = SystemClock.uptimeMillis() + 150;
            new Thread(() -> {
                while (SystemClock.uptimeMillis() < late) Thread.yield();
                field.text(s);
            }).start();
            return true;
        });
        JSONObject r = type("{\"text\":\"12\"}");
        assertEquals(r.toString(), "12", r.optString("value"));
        assertEquals(r.toString(), true, r.get("value_matches"));
        // A field that says the unit itself and has that number already.
        web("First number 12 square metres", false);
        shadowOf(field.info).setOnPerformActionListener((action, args) -> true);
        assertEquals(r.toString(), true, type("{\"text\":\"12\"}").get("value_matches"));
    }

    /** docs/tools.md said: "A visible editable candidate ... keeps the usual no_focused_field result". */
    @Test public void aVisibleCandidateDoesNotStopTheFallback() throws Exception {
        a.clear();
        keyboard();
        Node bar = Node.of(APP, "android.widget.EditText", 0, 10, 320, 50).edit().text("example.org");
        Node root = Node.of(APP, "FrameLayout", 0, 0, 320, 470).add(bar);
        a.app("Browser", root);
        ReflectionHelpers.callInstanceMethod(root.info, "setSealed", ReflectionHelpers.ClassParameter.from(boolean.class, true));
        EditorInfo info = new EditorInfo();
        info.packageName = APP;
        info.inputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT;
        editor = new Editor("");
        editor.selectsAll = true;
        ReflectionHelpers.setField(a.service, "currentEditor", new ImeEditor(info, editor));
        JSONObject r = type("{\"text\":\"x\",\"ime_fallback\":true}");
        r.remove("screen");
        assertEquals(r + " editor: " + editor.text, "ime_direct", r.optString("method"));
    }

    /** A terminal: the field that catches the keys follows the cursor of the page once something is typed, and is emptied. */
    private JSONObject terminal(String params) throws Exception {
        web("", true);
        offscreen(true);
        editor.onStep = () -> {
            editor.text = "";
            editor.start = editor.end = 0;
            offscreen(false);
        };
        JSONObject r = type(params);
        assertEquals("[ls]", editor.steps.toString());
        assertEquals(r.toString(), JSONObject.NULL, r.get("value_matches"));
        return r;
    }

    @Test public void aCatcherThatGetsAPlaceByNode() throws Exception {
        JSONObject r = terminal("{\"target\":{\"editable\":true},\"text\":\"ls\"}");
        assertTrue(r.toString(), r.optString("hint").contains("phone_screenshot"));
    }

    @Test public void aCatcherThatGetsAPlaceAtCursor() throws Exception {
        JSONObject r = terminal("{\"at_cursor\":true,\"text\":\"ls\"}");
        assertTrue(r.toString(), r.optString("hint").contains("phone_screenshot"));
    }

    @Test public void aCatcherAtCursorWithSubmit() throws Exception {
        JSONObject r = terminal("{\"at_cursor\":true,\"text\":\"ls\",\"submit\":true}");
        assertEquals(r.toString(), "value_unverified", r.optString("submit_reason"));
        assertEquals(r.toString(), false, r.get("submit_sent"));
    }

    /** An empty field that has the focus and was scrolled away: typing brings it back. */
    @Test public void anOrdinaryFieldScrolledAwayAtCursor() throws Exception {
        web("", false);
        offscreen(true);
        editor.onStep = () -> {
            offscreen(false);
            field.text(editor.text);
        };
        JSONObject r = type("{\"text\":\"Berlin\",\"at_cursor\":true}");
        assertEquals("Berlin", r.optString("value"));
        assertEquals(true, r.get("value_matches"));
        assertFalse(r.toString(), r.optString("hint").contains("draws"));
    }
}
