package me.hyunseob.droidpod;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.graphics.Rect;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.SurroundingText;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.util.ReflectionHelpers;

/** phone_type on a field: replacing one part of its text, and typing into one window of a split screen. */
@RunWith(RobolectricTestRunner.class)
public class TypeTextTest {
    private static final String MAIL = "com.example.mail";
    // Robolectric hands out copies of the nodes under a root, which do not show what the field is sent. The
    // field is therefore the root of its window here, and named by a target.
    private A11y a;
    private RpcDispatcher rpc;
    /** What reached the fields, in order. */
    private final List<String> sent = new ArrayList<>();

    @Before public void setup() throws Exception {
        TestApp.reset();
        A11y.reset();
        a = new A11y();
        PhoneAccessibilityService.instance = a.service;
        rpc = new RpcDispatcher(a.service);
    }

    /** The fields to come do not list that they take a text. */
    private boolean keepsQuiet;

    /** A field that takes text the way an EditText does. */
    private Node field(String pkg, int l, int t, int r, int b, String text) {
        Node field = Node.of(pkg, "android.widget.EditText", l, t, r, b).edit().focus().text(text);
        if (!keepsQuiet) field.info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT);
        shadowOf(field.info).setOnPerformActionListener((action, args) -> {
            if (action == AccessibilityNodeInfo.ACTION_SET_TEXT) {
                String s = args.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE).toString();
                sent.add(pkg + ": " + s);
                field.text(s);
                return true;
            }
            sent.add(pkg + ": action " + action);
            return true;
        });
        return field;
    }

    /** Lets the service finish the waits it has a limit for; Robolectric's clock only moves when told to. */
    private JSONObject dispatch(String action, String params) throws Exception {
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
            return rpc.dispatch(action, new JSONObject(params), SystemClock.uptimeMillis() + 20000, "test", 0);
        } finally {
            clock.interrupt();
            clock.join(1000);
        }
    }

    private void refused(String params, String code) throws Exception {
        int before = sent.size();
        JSONObject r = dispatch("type", params);
        assertEquals(r.toString(), code, r.optString("error_code"));
        assertEquals(r.toString(), "not_sent", r.getString("outcome"));
        assertEquals("nothing reached the field", before, sent.size());
    }

    @Test public void replacesOnePartOfALongDraft() throws Exception {
        String draft = "Dear Anna,\n" + "This sentence fills the draft. ".repeat(400) + "\nSee you on Monday.\nBen";
        Node field = field(MAIL, 0, 0, 320, 200, draft);
        a.app("Mail", field);

        JSONObject r = dispatch("type", "{\"target\":{\"editable\":true},\"replace\":\"on Monday\",\"text\":\"on Friday\",\"return_tree\":false}");
        assertEquals(r.toString(), "sent", r.optString("outcome"));
        assertTrue(r.getBoolean("value_matches"));
        String expected = draft.replace("Monday", "Friday");
        assertEquals("the rest of the draft is untouched", expected, field.info.getText().toString());
        assertEquals(draft.length(), r.getInt("value_length"));
        assertTrue("the part around the change", r.getString("value").startsWith("…") && r.getString("value").endsWith("See you on Friday.\nBen"));
        assertFalse("the old text is still in the field", r.has("value_before"));

        // An empty text deletes the part; a line break is a part like any other.
        r = dispatch("type", "{\"target\":{\"editable\":true},\"replace\":\"\\nBen\",\"text\":\"\",\"return_tree\":false}");
        assertEquals(r.toString(), "sent", r.optString("outcome"));
        assertEquals(expected.replace("\nBen", ""), field.info.getText().toString());

        // The activity of the phone (last_actions) says how much was typed, never what.
        String journal = ReflectionHelpers.callStaticMethod(RpcDispatcher.class, "journalJson",
                ReflectionHelpers.ClassParameter.from(String.class, "")).toString();
        assertTrue(journal, journal.contains("replace a part with 9 chars"));
        assertFalse(journal, journal.contains("Monday") || journal.contains("Friday"));
    }

    @Test public void refusesToGuessThePlace() throws Exception {
        Node field = field(MAIL, 0, 0, 320, 200, "Monday or Tuesday, not Monday night");
        a.app("Mail", field);
        refused("{\"target\":{\"editable\":true},\"replace\":\"Sunday\",\"text\":\"x\"}", "no_match");
        refused("{\"target\":{\"editable\":true},\"replace\":\"Monday\",\"text\":\"x\"}", "ambiguous_text");
        refused("{\"target\":{\"editable\":true},\"replace\":\"monday or\",\"text\":\"x\"}", "no_match");
        refused("{\"target\":{\"editable\":true},\"replace\":\"Tuesday\"}", "invalid_args");
        refused("{\"target\":{\"editable\":true},\"replace\":\"\",\"text\":\"x\"}", "invalid_args");
        refused("{\"target\":{\"editable\":true},\"replace\":\"Tuesday\",\"submit\":true}", "invalid_args");
        refused("{\"target\":{\"editable\":true},\"replace\":\"Tuesday\",\"text\":\"x\",\"append\":true}", "invalid_args");
        refused("{\"target\":{\"editable\":true},\"replace\":\"Tuesday\",\"text\":\"x\",\"ime_fallback\":true}", "invalid_args");
        assertTrue(sent.toString(), sent.isEmpty());

        // The hint shown in an empty field is not its text.
        field.text("Message").hint("Message").showingHint();
        refused("{\"target\":{\"editable\":true},\"replace\":\"Message\",\"text\":\"x\"}", "no_match");
        // A password is never searched, so nothing tells what is in it.
        field.info.setShowingHintText(false);
        field.password().text("hunter2");
        refused("{\"target\":{\"editable\":true},\"replace\":\"hunter\",\"text\":\"x\"}", "replace_unsupported");
        refused("{\"target\":{\"editable\":true},\"replace\":\"nothing\",\"text\":\"x\"}", "replace_unsupported");
    }

    @Test public void looksAgainOnceTheFieldHasTheFocus() throws Exception {
        Node field = field(MAIL, 0, 0, 320, 200, "at 10");
        field.info.setFocused(false);
        shadowOf(field.info).setOnPerformActionListener((action, args) -> {
            // The app rewrites its text when the field gets the focus.
            if (action == AccessibilityNodeInfo.ACTION_FOCUS) field.focus().text("at 10 or 10");
            if (action == AccessibilityNodeInfo.ACTION_SET_TEXT) sent.add("set");
            return true;
        });
        a.app("Mail", field);
        refused("{\"target\":{\"editable\":true},\"replace\":\"10\",\"text\":\"11\"}", "ambiguous_text");
    }

    /** Android gives only the start of such a text, and to change a part of it all of it is written again. */
    @Test public void neverLosesTheEndOfATextAndroidCuts() throws Exception {
        for (int n : new int[] {9_999, 10_000, 99_999, 100_000}) {
            Node field = field(MAIL, 0, 0, 320, 200, "Dear Anna" + "x".repeat(n - 9));
            a.clear().app("Mail", field);
            refused("{\"target\":{\"editable\":true},\"replace\":\"Anna\",\"text\":\"Ben\"}", "replace_unsupported");
            refused("{\"target\":{\"editable\":true},\"append\":true,\"text\":\"Ben\"}", "append_unsupported");
            JSONObject r = dispatch("type", "{\"target\":{\"editable\":true},\"text\":\"new\",\"return_tree\":false}");
            assertEquals("a whole new text is fine, " + n, "sent", r.optString("outcome"));
            assertTrue(r.toString(), r.getBoolean("value_before_may_be_cut") && !r.has("value_may_be_cut"));
        }
        for (int n : new int[] {9_998, 10_001, 15_000}) {
            Node field = field(MAIL, 0, 0, 320, 200, "Dear Anna" + "x".repeat(n - 9));
            a.clear().app("Mail", field);
            JSONObject r = dispatch("type", "{\"target\":{\"editable\":true},\"replace\":\"Anna\",\"text\":\"Ben\",\"return_tree\":false}");
            assertEquals(r.toString(), "sent", r.optString("outcome"));
            assertTrue(field.info.getText().toString().startsWith("Dear Benx"));
        }
    }

    /** A unit converter says which field it is and the unit, and the number between them. */
    @Test public void aNumberAmongTheFieldsOwnWordsIsRight() throws Exception {
        for (String[] t : new String[][] {{"First number 1 square metres", "84", "First number 84 square metres", "true"},
                {"First number 1 square metres", "1234.5", "First number 1,234.5 square metres", "true"},
                {"First number 1 square metres", "84", "First number 184 square metres", "false"},
                {"First number 1 square metres", "84", "First number 84 metres", "false"},
                {"First number 1 square metres", "1,5", "First number 15 square metres", "false"},
                {"First number 1 square metres", "eighty", "First number eighty square metres", "false"},
                {"3 of 9", "4", "4 of 9", "false"}, {"00, min", "7", "07, min", "true"}, {"12", "0", "120", "false"}}) {
            Node field = field(MAIL, 0, 0, 320, 200, t[0]);
            shadowOf(field.info).setOnPerformActionListener((action, args) -> {
                if (action == AccessibilityNodeInfo.ACTION_SET_TEXT) field.text(t[2]);
                return true;
            });
            a.clear().app("Mail", field);
            JSONObject r = dispatch("type", new JSONObject().put("target", new JSONObject().put("editable", true))
                    .put("text", t[1]).put("return_tree", false).toString());
            assertEquals(r.toString(), "sent", r.optString("outcome"));
            assertEquals(r.toString(), t[2], r.getString("value"));
            assertEquals(r.toString(), t[3], r.get("value_matches").toString());
        }
    }

    /** Android shows a web page's field only to its 10,000th character: whether the rest arrived is not known. */
    @Test public void aTextLongerThanCanBeReadIsNotCalledWrong() throws Exception {
        String typed = "Dear Anna, " + "x".repeat(11_000);
        for (boolean right : new boolean[] {true, false}) {
            Node field = field(MAIL, 0, 0, 320, 200, "old");
            shadowOf(field.info).setOnPerformActionListener((action, args) -> {
                if (action == AccessibilityNodeInfo.ACTION_SET_TEXT) field.text((right ? "" : "?") + typed.substring(0, right ? 10_000 : 9_999));
                return true;
            });
            a.clear().app("Mail", field);
            JSONObject r = dispatch("type", new JSONObject().put("target", new JSONObject().put("editable", true))
                    .put("text", typed).put("submit", true).put("return_tree", false).toString());
            assertEquals(r.toString(), "sent", r.optString("outcome"));
            assertEquals(right ? JSONObject.NULL : false, r.get("value_matches"));
            assertFalse(r.getBoolean("submit_sent"));
            assertEquals(right ? "value_unverified" : "value_mismatch", r.getString("submit_reason"));
            assertEquals("old", r.getString("value_before"));
        }
    }

    /** Replacing all of a long text gives the old one back whole: there may be no other copy. */
    @Test public void aReplacedDraftComesBackWhole() throws Exception {
        String draft = "0123456789".repeat(900);
        Node field = field(MAIL, 0, 0, 320, 200, draft);
        a.app("Mail", field);
        JSONObject r = dispatch("type", "{\"target\":{\"editable\":true},\"text\":\"new\",\"return_tree\":false}");
        assertEquals(draft, r.getString("value_before"));
        assertFalse(r.has("value_before_length"));

        field.text("0123456789".repeat(2100));
        r = dispatch("type", "{\"target\":{\"editable\":true},\"text\":\"new\",\"return_tree\":false}");
        assertEquals(21000, r.getInt("value_before_length"));
        assertTrue(r.getString("value_before").endsWith("…"));
    }

    /** The place that changed is in the answer, and the old text a second time only when the new one is not right. */
    @Test public void whatIsAddedToALongTextIsInTheAnswer() throws Exception {
        String books = "Human Acts - Han Kang\n".repeat(40), add = "Pachinko - Min Jin Lee \ud83d\udcd6";
        for (boolean right : new boolean[] {true, false}) {
            Node field = field(MAIL, 0, 0, 320, 200, books);
            if (!right) shadowOf(field.info).setOnPerformActionListener((action, args) -> {
                if (action == AccessibilityNodeInfo.ACTION_SET_TEXT) field.text(books + "Pach");
                return true;
            });
            a.clear().app("Notes", field);
            JSONObject r = dispatch("type", new JSONObject().put("target", new JSONObject().put("editable", true))
                    .put("text", add).put("append", true).put("return_tree", false).toString());
            assertEquals(r.toString(), right, r.getBoolean("value_matches"));
            assertEquals(!right, r.has("value_before"));
            assertEquals(right, r.getString("value").endsWith("Han Kang\n" + add));
            assertEquals(right, r.getString("value").startsWith("…"));
        }
    }

    // ---------------------------------------------------------------- one box per digit

    /**
     * Boxes of a login code in one row, of which the page fills more than one when it spreads a code. The first is
     * the root of the window, see {@link #a}: what is under it Robolectric reads anew each time.
     */
    private Node[] boxes(boolean spreads, String... held) {
        Node[] box = new Node[held.length];
        for (int i = 0; i < box.length; i++) {
            box[i] = Node.of(MAIL, "android.widget.EditText", 10 + 50 * i, 100, 50 + 50 * i, 140).edit().text(held[i]);
            if (i > 0) box[0].add(box[i]);
        }
        box[0].focus().desc("Digit 1").add(Node.of(MAIL, "android.widget.EditText", 10, 200, 300, 240).edit().text("in another row"));
        shadowOf(box[0].info).setOnPerformActionListener((action, args) -> {
            sent.add("action " + action);
            if (action != AccessibilityNodeInfo.ACTION_SET_TEXT) return true;
            String s = args.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE).toString();
            for (int k = 0; k < s.length() && k < (spreads ? box.length : 1); k++) box[k].text(s.substring(k, k + 1));
            return true;
        });
        a.clear().app("Login", box[0]);
        return box;
    }

    @Test public void aCodeSpreadOverItsBoxesIsRight() throws Exception {
        String type = "{\"target\":{\"desc\":\"Digit 1\"},\"return_tree\":false,\"submit\":true,\"text\":";
        boxes(true, "", "", "", "", "", "");
        JSONObject r = dispatch("type", type + "\"246472\"}");
        assertTrue(r.toString(), r.getBoolean("value_matches"));
        assertEquals("246472", r.getString("value"));
        assertEquals(6, r.getInt("value_in_fields"));
        // The keyboard has moved on to another box, so what a submit would do is not known.
        assertFalse(r.getBoolean("submit_sent"));
        assertEquals("value_in_fields", r.getString("submit_reason"));
        assertEquals("[action " + AccessibilityNodeInfo.ACTION_SET_TEXT + "]", sent.toString());

        // Only the first digit went in; or the rest of the row holds something else as well.
        String[][] wrong = {{"", "", "", "", "", ""}, {"", "4", "6", "4", "7", "3"}, {"", "4", "6", "4", "7", "2", "9"}, {"", "4", "6", "4"}};
        for (String[] held : wrong) {
            boxes(false, held);
            r = dispatch("type", type + "\"246472\"}");
            assertFalse(r.toString(), r.getBoolean("value_matches"));
            assertEquals("2", r.getString("value"));
            assertEquals("value_mismatch", r.getString("submit_reason"));
        }
        // Passwords are not read, not even to compare them.
        for (int secret : new int[] {0, 3}) {
            boxes(true, "", "", "", "", "", "")[secret].password();
            r = dispatch("type", type + "\"246472\"}");
            assertFalse(r.toString(), r.getBoolean("value_matches") || r.has("value_in_fields"));
        }
    }

    /** An EditText always tells its hint, and sets the flag for it only while it is empty: a quantity of 0. */
    @Test public void textThatEqualsTheHintIsText() throws Exception {
        Node field = field(MAIL, 0, 0, 320, 200, "").hint("0");
        a.app("Shop", field);
        field.text("0");
        for (int cursor : new int[] {-1, 0}) {
            field.info.setTextSelection(cursor, cursor);
            assertEquals("a toolkit that shows its hint without the flag", "", ScreenTree.realText(field.info));
        }
        field.info.setTextSelection(1, 1);
        JSONObject r = dispatch("type", "{\"target\":{\"editable\":true},\"text\":\"0\",\"return_tree\":false}");
        assertEquals(r.toString(), "0", r.optString("value"));
        assertTrue(r.getBoolean("value_matches"));
        r = dispatch("type", "{\"target\":{\"editable\":true},\"text\":\"5\",\"append\":true,\"return_tree\":false}");
        assertEquals("05", field.info.getText().toString());
        assertFalse("the old text is still in the field", r.has("value_before"));
        field.text("0");
        r = dispatch("type", "{\"target\":{\"editable\":true},\"text\":\"12\",\"replace\":\"0\",\"return_tree\":false}");
        assertEquals(r.toString(), "sent", r.optString("outcome"));
        assertEquals("12", field.info.getText().toString());
        field.info.setShowingHintText(true);
        assertEquals("the flag counts first", "", ScreenTree.realText(field.info));
    }

    @Test public void aFieldThatTakesNoTextSaysWhatToDo() throws Exception {
        for (boolean password : new boolean[] {false, true}) {
            Node field = field(MAIL, 0, 0, 320, 200, "");
            if (password) field.password();
            shadowOf(field.info).setOnPerformActionListener((action, args) -> false);
            a.clear().app("Mail", field);
            JSONObject r = dispatch("type", "{\"target\":{\"editable\":true},\"text\":\"x\"}");
            assertEquals(r.toString(), "set_text_failed", r.optString("error_code"));
            assertTrue(r.toString(), r.getString("hint").contains(password ? "Ask the user" : "Tap the field"));
        }
    }

    /** The service with fields that can have the focus, which Robolectric cannot tell. */
    public static final class Focused extends PhoneAccessibilityService {
        static final List<Node> fields = new ArrayList<>();
        /** What a browser names in place of the field that has the focus; or null. */
        static AccessibilityNodeInfo named;

        @Override
        public AccessibilityNodeInfo findFocus(int focus) {
            if (named != null) return named;
            for (Node n : fields) if (n.info.isFocused()) return n.info;
            return null;
        }
    }

    /** A portal shows a search field that opens the real one, over the page, as soon as it gets the focus: that one gets the text. */
    @org.robolectric.annotation.Config(shadows = InPage.class)
    @Test public void aFieldThatOnlyOpensAnotherPassesTheTextOn() throws Exception {
        a = new A11y(Focused.class);
        PhoneAccessibilityService.instance = a.service;
        rpc = new RpcDispatcher(a.service);
        for (String what : new String[] {"page", "page, late", "page, busy", "page, search", "page, late search", "page, send", "page, filled", "page, password", "next page", "app",
                "focused before"}) for (String named : what.startsWith("page") || what.startsWith("focused") ? new String[] {"", "page", "old", "view"} : new String[] {""}) {
            boolean web = !what.equals("app"), before = what.equals("focused before");
            Node stand = field(MAIL, 0, 60, 320, 100, ""), real = field(MAIL, 0, 0, 320, 50, "");
            List<String> entered = new ArrayList<>();
            for (Node n : new Node[] {stand, real}) {
                if (web) n.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "searchBox");
                n.info.setFocused(false);
            }
            Focused.named = InPage.gone = null;
            InPage.missing = 0;
            java.util.concurrent.atomic.AtomicReference<Runnable> late = new java.util.concurrent.atomic.AtomicReference<>();
            Node[] shown = {null};
            // What Android answers for a browser that does not know the question itself: the view with the page.
            Node holder = Node.of(MAIL, "android.view.SurfaceView", 0, 0, 320, 470);
            Runnable show = () -> {
                Node page = shown[0] = Node.of(MAIL, web ? "android.webkit.WebView" : "android.widget.FrameLayout", 0, 0, 320, 470);
                if (web) page.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "rootWebArea");
                a.clear().app("Portal", page.add(real, stand));
                holder.into(a.service.getWindows().get(0));
            };
            // As the browser says of every input.
            for (Node n : new Node[] {stand, real}) n.inputType(android.text.InputType.TYPE_CLASS_TEXT);
            shadowOf(stand.info).setOnPerformActionListener((action, args) -> {
                if (action == AccessibilityNodeInfo.ACTION_SET_TEXT || before) return false;
                stand.info.setFocused(false);
                Focused.named = named.isEmpty() ? null : named.equals("page") ? shown[0].info : named.equals("old") ? stand.info : holder.info;
                if (what.equals("next page")) show.run();
                if (what.endsWith("late")) after(1000, real::focus);
                else real.focus();
                boolean send = what.endsWith("send");
                if (what.endsWith("late search")) {
                    // The keyboard is at the first field for a moment longer.
                    keyboardOf(MAIL, android.text.InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_GO);
                    late.set(() -> keyboardOf(MAIL, android.text.InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_SEARCH));
                } else if (send || what.endsWith("search")) {
                    keyboardOf(MAIL, android.text.InputType.TYPE_CLASS_TEXT, send ? EditorInfo.IME_ACTION_SEND : EditorInfo.IME_ACTION_SEARCH);
                }
                return true;
            });
            real.info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER);
            shadowOf(real.info).setOnPerformActionListener((action, args) -> {
                if (action == AccessibilityNodeInfo.ACTION_SET_TEXT) {
                    real.text(args.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE).toString());
                    if (late.get() != null) after(400, late.get());
                    if (what.endsWith("busy")) InPage.missing = 2;
                } else entered.add("" + action);
                return true;
            });
            stand.id("stand");
            real.id("real");
            if (what.endsWith("filled")) real.text("old");
            if (what.endsWith("password")) real.info.setPassword(true);
            if (before) real.focus();
            Focused.fields.clear();
            java.util.Collections.addAll(Focused.fields, stand, real);
            show.run();
            if (before) {
                keyboardOf(MAIL, android.text.InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_SEARCH);
                Focused.named = named.isEmpty() ? null : named.equals("page") ? shown[0].info : named.equals("old") ? real.info : holder.info;
            }
            JSONObject r = dispatch("type", "{\"target\":{\"res_id\":\"stand\"},\"text\":\"x\",\"submit\":true}");
            for (Thread t : later) t.join(5000);
            later.clear();
            // Nobody named the real field: only a search goes out there.
            assertEquals(what + r, what.endsWith("search") ? 1 : 0, entered.size());
            if (what.startsWith("page") && !what.endsWith("filled") && !what.endsWith("password")) {
                assertEquals(what + r, "x", String.valueOf(real.info.getText()));
                assertEquals(what + r, "real", r.getJSONObject("field").getString("res_id"));
                assertTrue(what + r, r.getBoolean("value_matches"));
                assertEquals(what + r, what.endsWith("search"), r.getBoolean("submit_sent"));
                if (!what.endsWith("search")) assertEquals(what + r, "no_ime_action", r.getString("submit_reason"));
                continue;
            }
            assertEquals(what, what.endsWith("filled") ? "old" : "", String.valueOf(real.info.getText()));
            assertEquals(r.toString(), "set_text_failed", r.optString("error_code"));
            assertEquals(what + r, what.endsWith("filled"), r.getString("hint").contains("without a target"));
        }
    }

    /** Robolectric hands out copies of nodes: a field of a page that is read anew is what it is by now, or gone. */
    @org.robolectric.annotation.Implements(AccessibilityNodeInfo.class)
    public static class InPage extends org.robolectric.shadows.ShadowAccessibilityNodeInfo {
        static AccessibilityNodeInfo gone;
        /** How often no field is there for a moment. */
        static int missing;
        @org.robolectric.annotation.RealObject private AccessibilityNodeInfo copy;

        @org.robolectric.annotation.Implementation
        protected boolean refresh() {
            for (Node n : Focused.fields) {
                if (copy == n.info || !n.info.getViewIdResourceName().equals(copy.getViewIdResourceName())) continue;
                if (n.info == gone || missing > 0 && missing-- > 0) return false;
                copy.setText(n.info.getText());
                copy.setFocused(n.info.isFocused());
            }
            return true;
        }
    }

    /**
     * The search field of Wikipedia's first page takes the text, and then another one stands in its place, over the page. A
     * form or the boxes of a code go on to their next field by themselves as well, and a chat has a new one for each message.
     * That takes a while, and the first field can go between the text and the Enter, which it then refuses, or forgets.
     */
    @org.robolectric.annotation.Config(shadows = InPage.class)
    @Test public void aFieldThatThePagePutsInItsPlaceIsSubmitted() throws Exception {
        a = new A11y(Focused.class);
        PhoneAccessibilityService.instance = a.service;
        rpc = new RpcDispatcher(a.service);
        long without = 0;
        for (String what : new String[] {"gone, with the text", "stays, with the text", "gone, with the text a second later", "gone, empty", "cleared, empty",
                "gone", "stays, empty, no submit", "stays, empty, code", "stays, same code", "submit, gone, empty", "submit, stays, empty",
                "submit, gone, with the text", "submit fails, gone, empty", "gone, later another with the text", "submit fails, gone, later another with the text",
                "submit fails, gone, with the text a second later", "submit fails, stays, with the text", "submit fails",
                "search, stays, with the text a second later", "search, stays, later another with the text", "search, stays",
                "search, stays, chat with the text",
                "search, gone, with the text", "search, gone, chat with the text", "search, gone",
                "search, bare, gone, with the text", "search, bare, gone, chat with the text", "search, bare, gone", "search, bare, gone, next page with the text",
                "search, bare, gone, next page in the same view with the text"}) for (String named : what.contains("with the text") ? new String[] {"", "page", "old", "view"} : new String[] {""}) {
            Node stand = field(MAIL, 0, 60, 320, 100, ""), real = field(MAIL, 0, 0, 320, 50, "");
            List<String> entered = new ArrayList<>();
            boolean search = what.startsWith("search"), late = what.startsWith("submit") || search;
            boolean other = !what.equals("gone") && !what.equals("submit fails") && !what.equals("search, stays") && !what.endsWith(", gone"), code = what.endsWith("code"), submit = !what.endsWith("no submit");
            String text = code ? "7" : "Galaxy";
            Node page = Node.of(MAIL, "android.webkit.WebView", 0, 0, 320, 470).text("Encyclopedia"), holder = Node.of(MAIL, "android.view.SurfaceView", 0, 0, 320, 470);
            Runnable open = () -> {
                if (what.equals("submit fails")) return;
                stand.info.setFocused(false);
                Focused.named = named.isEmpty() ? null : named.equals("page") ? page.info : named.equals("old") ? stand.info : holder.info;
                if (what.contains("gone")) InPage.gone = stand.info;
                if (what.startsWith("cleared")) stand.text("");
                if (what.contains("later another")) {
                    after(1200, () -> {
                        real.text(text);
                        real.focus();
                    });
                    return;
                }
                if (other) real.focus();
                if (what.contains("chat")) keyboardOf(MAIL, android.text.InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_SEND);
                if (what.contains("same view")) page.text("Results");
                else if (what.contains("next page")) {
                    // The results, with what was searched for in a field of theirs.
                    Node results = Node.of(MAIL, "android.webkit.WebView", 0, 0, 320, 470).text("Encyclopedia");
                    results.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "rootWebArea");
                    a.clear().app("Encyclopedia", results.add(real));
                }
                if (what.endsWith("with the text") || what.endsWith("same code")) real.text(text);
                if (what.endsWith("a second later")) after(1000, () -> real.text(text));
            };
            for (Node n : new Node[] {stand, real}) {
                n.inputType(android.text.InputType.TYPE_CLASS_TEXT).info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "searchBox");
                n.info.setFocused(false);
                n.info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER);
                shadowOf(n.info).setOnPerformActionListener((action, args) -> {
                    if (action == AccessibilityNodeInfo.ACTION_FOCUS) {
                        n.focus();
                        if (search) keyboardOf(MAIL, android.text.InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_SEARCH);
                    }
                    if (action == AccessibilityNodeInfo.ACTION_SET_TEXT) {
                        n.text(args.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE).toString());
                        if (!late) open.run();
                    }
                    if (action == AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId()) {
                        if (late && n == stand) open.run();
                        if (what.startsWith("submit fails") && n == stand) return false;
                        entered.add(n == stand ? "stand" : "real");
                    }
                    return true;
                });
            }
            stand.id("stand");
            real.id("real");
            InPage.gone = null;
            Focused.named = null;
            Focused.fields.clear();
            java.util.Collections.addAll(Focused.fields, stand, real);
            page.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", "rootWebArea");
            a.clear().app("Encyclopedia", page.add(real, stand));
            holder.into(a.service.getWindows().get(0));
            long start = SystemClock.uptimeMillis();
            JSONObject r = dispatch("type", "{\"target\":{\"res_id\":\"stand\"},\"text\":\"" + text + "\",\"return_tree\":" + !(what.startsWith("stays, ") || what.contains("bare"))
                    + (submit ? ",\"submit\":true}" : "}"));
            long took = SystemClock.uptimeMillis() - start;
            for (Thread t : later) t.join(5000);
            later.clear();
            assertEquals(what + r, "sent", r.optString("outcome"));
            boolean fails = what.startsWith("submit fails"), along = (!late || fails || search && !what.contains("chat") && !what.contains("next page")) && what.contains("with the text");
            boolean stays = what.startsWith("stays, empty") || code;
            assertEquals(what + r, along ? search ? "[stand, real]" : "[real]" : late && !fails || stays && submit ? "[stand]" : "[]", entered.toString());
            if (submit) assertEquals(what + r, !entered.isEmpty(), r.getBoolean("submit_sent"));
            String hint = r.optString("hint");
            if (along) {
                assertEquals(what + r, "real", r.getJSONObject("field").getString("res_id"));
                assertEquals(what + r, text, r.getString("value"));
                assertTrue(what + r, r.getBoolean("value_matches"));
            } else {
                assertFalse(what + r, r.has("field"));
                // Nothing went out, so that the text belongs there.
                assertEquals(what + r, what.endsWith("empty") && (!late || fails) && !stays, hint.contains("If it is empty, type there"));
                assertEquals(what + r, what.equals("gone"), hint.contains("while the text went in"));
                assertEquals(what + r, what.equals("submit, gone, with the text") || what.contains("chat"), hint.contains("has the cursor and your text now"));
                if (fails) assertEquals(what + r, "ime_action_failed", r.getString("submit_reason"));
                if (what.equals("submit fails")) assertTrue(what + " took " + took, took < 1500);
                // Mostly the field has gone with the results: no other one is waited for.
                if (what.equals("submit, gone, empty")) without = took;
                if (what.startsWith("search") && what.endsWith(", gone")) assertTrue(what + " took " + took + ", without a search " + without, took < without + 500);
                if (what.equals("submit, stays, empty") || what.equals("search, stays")) assertTrue(what + r, hint.contains("do not type it again"));
                if (what.equals("submit, gone, empty")) assertEquals(what + r, "", hint);
                if (!submit) assertTrue(what + " took " + took, took < 1500);
            }
        }
    }

    // ---------------------------------------------------------------- the submit and the connection it goes through

    private final List<Thread> later = new ArrayList<>();

    private void after(int ms, Runnable what) {
        long at = SystemClock.uptimeMillis() + ms;
        Thread t = new Thread(() -> {
            while (SystemClock.uptimeMillis() < at) Thread.yield();
            what.run();
        });
        later.add(t);
        t.start();
    }

    /** One or two apps, with the field that is typed into in the right one. Its text is set as an EditText does. */
    private void submitScreen(boolean two, Runnable onText) {
        split("com.example.chat", MAIL, "", "");
        if (!two) a.clear().app("Mail", rightField);
        shadowOf(rightField.info).setOnPerformActionListener((action, args) -> {
            if (action != AccessibilityNodeInfo.ACTION_SET_TEXT) return true;
            ReflectionHelpers.callInstanceMethod(rightField.info, "setSealed", ReflectionHelpers.ClassParameter.from(boolean.class, false));
            rightField.text(args.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE).toString());
            onText.run();
            return true;
        });
    }

    private JSONObject typeAndSubmit() throws Exception {
        JSONObject r = dispatch("type", "{\"target\":{\"editable\":true},\"text\":\"hi\",\"submit\":true}");
        for (Thread t : later) t.join(5000);
        later.clear();
        assertEquals(r.toString(), "sent", r.optString("outcome"));
        return r;
    }

    /**
     * A field opens the keyboard anew when its text is set. The old connection is closed at once, which only its
     * silence tells: Android names the next one a moment later.
     */
    @Test public void theSubmitWaitsForTheConnectionThatIsOpen() throws Exception {
        for (boolean two : new boolean[] {false, true}) {
            Keyboard[] k = new Keyboard[2];
            submitScreen(two, () -> {
                k[0].silent = true;
                after(200, () -> k[1] = keyboardOf(MAIL));
            });
            k[0] = keyboardOf(MAIL);
            JSONObject r = typeAndSubmit();
            assertTrue(r.toString(), r.getBoolean("submit_sent"));
            assertEquals("editor_action", r.getString("submit_method"));
            assertTrue(k[0].commits.toString(), k[0].commits.isEmpty());
            assertEquals("[submit]", k[1].commits.toString());
        }
    }

    /** A browser says what a number field holds as its state, and says that it has no text. */
    @Test public void aNumberFieldOfAWebPageHoldsItsState() throws Exception {
        split("com.example.chat", MAIL, "", "");
        a.clear().app("Mail", rightField);
        rightField.inputType(android.text.InputType.TYPE_CLASS_NUMBER).info.getExtras().putCharSequence("AccessibilityNodeInfo.chromeRole", "spinButton");
        shadowOf(rightField.info).setOnPerformActionListener((action, args) -> {
            if (action != AccessibilityNodeInfo.ACTION_SET_TEXT) return true;
            ReflectionHelpers.callInstanceMethod(rightField.info, "setSealed", ReflectionHelpers.ClassParameter.from(boolean.class, false));
            rightField.state(args.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE).toString());
            return true;
        });
        for (String[] c : new String[][] {{"-42", "", "-42"}, {"7", "", "7"}, {"5", ",\"append\":true", "75"}}) {
            JSONObject r = dispatch("type", "{\"target\":{\"editable\":true},\"text\":\"" + c[0] + "\"" + c[1] + "}");
            assertEquals(r.toString(), c[2], r.getString("value"));
            assertTrue(r.toString(), r.getBoolean("value_matches"));
            assertEquals(r.toString(), "set_text", r.getString("method"));
        }
        ScreenTree.N n = ScreenTree.describe(rightField.info);
        assertEquals("75", n.text);
        assertEquals("", ControlInfo.state(n));
        rightField.hint("75"); // the number is no hint, whatever stands there while the field is empty
        assertEquals("75", ScreenTree.describe(rightField.info).text);
        rightField.info.setText(null);
        assertEquals("75", ScreenTree.describe(rightField.info).text);
        rightField.state("펼쳐짐"); // what a search field says of its list is not in it
        assertEquals("", ScreenTree.realText(rightField.info));
        // While it is empty its label is its text to Android.
        rightField.hint(null).state(null).text("How many");
        n = ScreenTree.describe(rightField.info);
        assertEquals("", n.text);
        assertEquals("How many", n.hint);
        assertEquals("", ScreenTree.realText(rightField.info));
        rightField.state("75");
        assertEquals("75", ScreenTree.describe(rightField.info).text);
        assertEquals("75", ScreenTree.realText(rightField.info));
    }

    /** The browser refuses a word for a number and every text for a date, and says that it took it. */
    @Test public void aFieldForANumberOrADateSaysSo() throws Exception {
        for (int type : new int[] {android.text.InputType.TYPE_CLASS_NUMBER, android.text.InputType.TYPE_CLASS_DATETIME, android.text.InputType.TYPE_CLASS_TEXT}) {
            split("com.example.chat", MAIL, "", "");
            a.clear().app("Mail", rightField);
            rightField.inputType(type).info.getExtras().putCharSequence("AccessibilityNodeInfo.chromeRole", "textField");
            shadowOf(rightField.info).setOnPerformActionListener((action, args) -> true);
            JSONObject r = dispatch("type", "{\"target\":{\"editable\":true},\"text\":\"soon\"}");
            assertFalse(r.toString(), r.getBoolean("value_matches"));
            assertTrue(r.toString(), r.getString("hint").startsWith(type == android.text.InputType.TYPE_CLASS_NUMBER ? "This field takes only a number"
                    : type == android.text.InputType.TYPE_CLASS_DATETIME ? "This field takes only a date" : "The field shows nothing of the text"));
        }
    }

    /** Wikipedia puts another search field in the place of the first one while it loads: what was submitted there is lost. */
    @Test public void aPageThatStaysAfterTheSubmitIsSaid() throws Exception {
        for (boolean web : new boolean[] {true, false}) {
            submitScreen(false, () -> { });
            if (web) rightField.inputType(android.text.InputType.TYPE_CLASS_TEXT).info.getExtras().putCharSequence("AccessibilityNodeInfo.chromeRole", "searchBox");
            keyboardOf(MAIL);
            JSONObject r = typeAndSubmit();
            assertTrue(r.toString(), r.getBoolean("submit_sent"));
            assertEquals(r.toString(), web, r.optString("hint").contains("click a suggestion"));
        }
    }

    /** Some editors never give their text and are open all the same: no wait, and none of their connections is taken for closed. */
    @Test public void aFieldThatKeepsItsTextToItselfIsSubmittedAtOnce() throws Exception {
        for (boolean two : new boolean[] {false, true}) {
            Keyboard[] k = new Keyboard[1];
            submitScreen(two, () -> k[0].mute = true);
            k[0] = keyboardOf(MAIL);
            JSONObject r = typeAndSubmit();
            assertTrue(r.toString(), r.getBoolean("submit_sent"));
            assertEquals("[submit]", k[0].commits.toString());
            assertEquals("asked once", 1, k[0].reads);
        }
    }

    /** A field that does not say so may take a text all the same. The keyboard, which is asked first, is in no such field. */
    @Test public void anEmptyFieldWithoutTheActionStillGetsIt() throws Exception {
        keepsQuiet = true;
        for (String held : new String[] {"", "old"}) {
            submitScreen(false, () -> { });
            ReflectionHelpers.callInstanceMethod(rightField.info, "setSealed", ReflectionHelpers.ClassParameter.from(boolean.class, false));
            rightField.text(held);
            keyboardOf(MAIL).silent = true;
            JSONObject r = dispatch("type", "{\"target\":{\"editable\":true},\"text\":\"hi\",\"append\":true}");
            assertEquals(r.toString(), held.isEmpty() ? "sent" : "not_sent", r.optString("outcome"));
            assertEquals(held.isEmpty() ? "hi" : "old", String.valueOf(rightField.info.getText()));
        }
    }

    /** Robolectric hands out copies of what is in a window; here one is read anew, by its place, as on a phone. */
    @org.robolectric.annotation.Implements(AccessibilityNodeInfo.class)
    public static class Fresh extends org.robolectric.shadows.ShadowAccessibilityNodeInfo {
        static final List<Node> live = new ArrayList<>();
        @org.robolectric.annotation.RealObject private AccessibilityNodeInfo copy;

        @org.robolectric.annotation.Implementation
        @Override
        protected boolean refresh() {
            Rect b = new Rect(), at = new Rect();
            copy.getBoundsInScreen(b);
            for (Node n : live) {
                n.info.getBoundsInScreen(at);
                if (!at.equals(b) || n.info == copy) continue;
                seal(copy, false);
                copy.setText(n.info.getText());
                seal(copy, true);
                return true;
            }
            return super.refresh();
        }
    }

    private static void seal(AccessibilityNodeInfo n, boolean sealed) {
        ReflectionHelpers.callInstanceMethod(n, "setSealed", ReflectionHelpers.ClassParameter.from(boolean.class, sealed));
    }

    /** The seconds of a timer in One UI: a picker until it is tapped, then a field of its own, a little higher up. */
    @org.robolectric.annotation.Config(shadows = Fresh.class)
    @Test public void aNumberThatBecomesAFieldWhenTappedGetsTheText() throws Exception {
        for (int[] c : new int[][] {{1, AccessibilityNodeInfo.ACTION_CLICK}, {1, AccessibilityNodeInfo.ACTION_FOCUS}, {0, AccessibilityNodeInfo.ACTION_CLICK}}) {
            boolean same = c[0] == 1;
            int turns = c[1];
            List<Integer> did = new java.util.ArrayList<>();
            Node picker = Node.of(MAIL, "android.widget.EditText", 200, 200, 300, 260).edit().click().id(MAIL + ":id/numberpicker_input").text(", sec");
            Node minutes = Node.of(MAIL, "android.widget.EditText", 80, 180, 180, 240).edit().click().id(MAIL + ":id/numberpicker_input").text("00, min");
            Node field = Node.of(MAIL, "android.widget.EditText", 200, 180, 300, 240).edit().click().id(MAIL + ":id/numberpicker_input").text("00, sec");
            Fresh.live.clear();
            Fresh.live.addAll(java.util.Arrays.asList(minutes, field));
            for (Node n : Fresh.live) {
                n.info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT);
                shadowOf(n.info).setOnPerformActionListener((action, args) -> {
                    if (action != AccessibilityNodeInfo.ACTION_SET_TEXT) return true;
                    seal(n.info, false);
                    n.text("0" + args.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE) + (n == field ? ", sec" : ", min"));
                    seal(n.info, true);
                    return true;
                });
            }
            Node page = Node.of(MAIL, "FrameLayout", 0, 0, 320, 470).add(picker);
            shadowOf(picker.info).setOnPerformActionListener((action, args) -> {
                did.add(action);
                if (action == AccessibilityNodeInfo.ACTION_SET_TEXT) return false;
                if (action != turns) return true;
                (same ? field : minutes).focus();
                List<AccessibilityNodeInfo> shown = ReflectionHelpers.getField(shadowOf(page.info), "children");
                shown.clear();
                page.add(minutes, field);
                for (Node n : new Node[] {minutes, field}) {
                    n.into(page.info.getWindow());
                    seal(n.info, true);
                }
                shadowOf(picker.info).setRefreshReturnValue(false);
                return true;
            });
            a.clear().app("Clock", page);
            // Its focus is asked for.
            seal(page.info, true);
            JSONObject r = dispatch("type", "{\"target\":{\"text\":\", sec\",\"editable\":true},\"text\":\"7\"}");
            assertEquals(r.toString(), same ? "sent" : "not_sent", r.optString("outcome"));
            assertEquals("00, min", String.valueOf(minutes.info.getText()));
            assertEquals(same ? "07, sec" : "00, sec", String.valueOf(field.info.getText()));
            if (same) assertTrue(r.toString(), r.getBoolean("value_matches"));
            // The app of a Samsung phone does it for the focus already: a click would come on top of that.
            if (turns == AccessibilityNodeInfo.ACTION_FOCUS) assertFalse(did.toString(), did.contains(AccessibilityNodeInfo.ACTION_CLICK));
        }
    }

    /**
     * The same in a wheel of One UI 8, where the focus alone changes nothing but the flag, and a wheel that takes no text
     * says that it has the focus. Elsewhere the other field can come only while the text is refused.
     */
    /** A wheel that takes no text can open a dialog of its own when it is clicked: once. */
    @Test public void aWheelWithoutAFieldIsClickedOnce() throws Exception {
        List<Integer> did = new java.util.ArrayList<>();
        Node number = Node.of(MAIL, "android.widget.EditText", 200, 200, 300, 260).edit().click().text("7");
        shadowOf(number.info).setOnPerformActionListener((action, args) -> {
            did.add(action);
            return action == AccessibilityNodeInfo.ACTION_CLICK;
        });
        a.clear().app("Clock", Node.of(MAIL, "FrameLayout", 0, 0, 320, 470).add(Node.of(MAIL, "android.widget.NumberPicker", 200, 100, 300, 360).add(
                Node.of(MAIL, "android.widget.Button", 200, 100, 300, 200).click().text("6"), number)));
        JSONObject r = dispatch("type", "{\"target\":{\"text\":\"7\",\"editable\":true},\"text\":\"8\"}");
        assertNotEquals(r.toString(), "sent", r.optString("outcome"));
        assertEquals(did.toString(), 1, java.util.Collections.frequency(did, AccessibilityNodeInfo.ACTION_CLICK));
    }

    @org.robolectric.annotation.Config(shadows = Fresh.class)
    @Test public void theNumberOfAWheelIsClickedBeforeItIsWritten() throws Exception {
        for (boolean wheel : new boolean[] {true, false}) {
            for (int ms : wheel ? new int[] {0, 200} : new int[] {0}) {
                List<Integer> did = new java.util.ArrayList<>();
                Node number = Node.of(MAIL, "android.widget.EditText", 200, 200, 300, 260).edit().click().id(MAIL + ":id/numberpicker_input").text(", sec");
                Node field = Node.of(MAIL, "android.widget.EditText", 200, 180, 300, 240).edit().click().id(MAIL + ":id/numberpicker_input").text("00, sec");
                Fresh.live.clear();
                Fresh.live.add(field);
                field.info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT);
                shadowOf(field.info).setOnPerformActionListener((action, args) -> {
                    if (action != AccessibilityNodeInfo.ACTION_SET_TEXT) return true;
                    seal(field.info, false);
                    field.text(args.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE) + ", sec");
                    seal(field.info, true);
                    return true;
                });
                Node picker = Node.of(MAIL, wheel ? "android.widget.NumberPicker" : "android.widget.FrameLayout", 200, 100, 300, 360).add(
                        Node.of(MAIL, "android.widget.Button", 200, 100, 300, 200).click().text("59"), number,
                        Node.of(MAIL, "android.widget.Button", 200, 260, 300, 360).click().text("01"));
                Node page = Node.of(MAIL, "FrameLayout", 0, 0, 320, 470).add(picker);
                Runnable swap = () -> {
                    field.focus();
                    List<AccessibilityNodeInfo> shown = ReflectionHelpers.getField(shadowOf(page.info), "children");
                    shown.clear();
                    page.add(field);
                    field.into(page.info.getWindow());
                    seal(field.info, true);
                };
                shadowOf(number.info).setOnPerformActionListener((action, args) -> {
                    did.add(action);
                    // It goes on saying so when it is a field already.
                    seal(number.info, false);
                    number.focus();
                    seal(number.info, true);
                    if (action == (wheel ? AccessibilityNodeInfo.ACTION_CLICK : AccessibilityNodeInfo.ACTION_SET_TEXT)) {
                        if (ms == 0) swap.run();
                        else after(ms, swap);
                    }
                    return action != AccessibilityNodeInfo.ACTION_SET_TEXT;
                });
                a.clear().app("Clock", page);
                seal(page.info, true);
                JSONObject r = dispatch("type", "{\"target\":{\"text\":\", sec\",\"editable\":true},\"text\":\"7\"}");
                assertEquals(wheel + " " + ms + did + r, "sent", r.optString("outcome"));
                assertEquals("7, sec", String.valueOf(field.info.getText()));
                assertTrue(r.toString(), r.getBoolean("value_matches"));
                if (wheel) assertEquals("[" + AccessibilityNodeInfo.ACTION_CLICK + "]", did.toString());
            }
        }
    }

    /** An editor that tells nothing at all gets the submit as before, half a second later. */
    @Test public void aFieldThatNeverTellsAnythingIsStillSubmitted() throws Exception {
        for (boolean two : new boolean[] {false, true}) {
            Keyboard[] k = new Keyboard[1];
            submitScreen(two, () -> k[0].silent = true);
            k[0] = keyboardOf(MAIL);
            JSONObject r = typeAndSubmit();
            assertTrue(r.toString(), r.getBoolean("submit_sent"));
            assertEquals("[submit]", k[0].commits.toString());
        }
    }

    @Test public void aPasswordIsSubmittedToTheOpenConnectionAndNeverRead() throws Exception {
        Keyboard[] k = new Keyboard[2];
        submitScreen(false, () -> {
            rightField.text("••");
            k[0].silent = true;
            after(200, () -> k[1] = passwordKeyboard());
        });
        ReflectionHelpers.callInstanceMethod(rightField.info, "setSealed", ReflectionHelpers.ClassParameter.from(boolean.class, false));
        rightField.password();
        k[0] = passwordKeyboard();
        JSONObject r = typeAndSubmit();
        assertTrue(r.toString(), r.getBoolean("submit_sent"));
        assertTrue(k[0].commits.toString(), k[0].commits.isEmpty());
        assertEquals("[submit]", k[1].commits.toString());
        assertEquals(0, k[0].reads + k[1].reads);
    }

    private Keyboard passwordKeyboard() {
        return keyboardOf(MAIL, android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD,
                EditorInfo.IME_ACTION_SEND);
    }

    /** The text went in and the submit did not: whoever repeats the call has the text in the field twice. */
    @Test public void aStoppedSubmitSaysHowToSubmitAlone() throws Exception {
        ReentrantLock turns = ReflectionHelpers.getField(a.service, "gestureLock");
        Thread other = new Thread(() -> {
            turns.lock();
            try {
                Thread.sleep(60_000);
            } catch (InterruptedException done) {
                turns.unlock();
            }
        });
        submitScreen(true, () -> {
            if (other.getState() != Thread.State.NEW) return;
            other.start();
            while (!turns.hasQueuedThread(other)) Thread.yield();
        });
        Keyboard k = keyboardOf(MAIL);
        JSONObject r = typeAndSubmit();
        assertEquals(r.toString(), "busy", r.optString("error_code"));
        assertEquals("busy", r.getString("submit_reason"));
        assertFalse(r.getBoolean("submit_sent"));
        assertTrue(r.getInt("retry_after_ms") > 0);
        assertTrue(r.getString("hint").contains("Do not send the text again") && r.getString("hint").contains("submit:true"));
        assertTrue("the caller sees where it stands", r.has("screen"));
        assertTrue(k.commits.isEmpty());
        other.interrupt();
        other.join(5000);
        r = dispatch("type", "{\"target\":{\"editable\":true},\"submit\":true}");
        assertTrue(r.toString(), r.optBoolean("submit_sent"));
        assertEquals("[submit]", k.commits.toString());
        assertEquals("hi", rightField.info.getText().toString());
    }

    /** Whatever goes wrong with a submit, the turn is given back: every later input would be busy for good. */
    @Test public void aSubmitThatBreaksGivesItsTurnBack() throws Exception {
        ReentrantLock turns = ReflectionHelpers.getField(a.service, "gestureLock");
        Keyboard[] k = new Keyboard[1];
        submitScreen(true, () -> k[0].broken = new LinkageError("gone"));
        k[0] = keyboardOf(MAIL);
        JSONObject r = dispatch("type", "{\"target\":{\"editable\":true},\"text\":\"hi\",\"submit\":true}");
        // The text is in, and the submit did not go out yet.
        assertEquals(r.toString(), "sent", r.optString("outcome"));
        assertFalse(r.toString(), r.getBoolean("submit_sent"));
        assertEquals(r.toString(), "internal_error", r.getString("submit_reason"));
        assertFalse(turns.isLocked());
        k[0].broken = null;
        r = dispatch("type", "{\"target\":{\"editable\":true},\"submit\":true}");
        assertTrue(r.toString(), r.optBoolean("submit_sent"));
    }

    /** Once the submit is on its way, nobody knows what it did: the text that is in says nothing about it. */
    @Test public void aSubmitThatBreaksOnItsWayIsNotToldAsNotSent() throws Exception {
        submitScreen(true, () -> { });
        EditorInfo info = new EditorInfo();
        info.packageName = MAIL;
        info.inputType = android.text.InputType.TYPE_CLASS_TEXT;
        info.imeOptions = EditorInfo.IME_ACTION_SEND;
        Keyboard k = new Keyboard();
        k.onSubmit = () -> {
            throw new LinkageError("gone");
        };
        // As the service makes it: every step that reaches the app is counted as an input first.
        ReflectionHelpers.setField(a.service, "currentEditor", new ImeEditor(info, () -> InputPauseGuard.beforeInput(a.service), k));
        JSONObject r = dispatch("type", "{\"target\":{\"editable\":true},\"text\":\"hi\",\"submit\":true}");
        assertEquals("[submit]", k.commits.toString());
        assertEquals(r.toString(), "unknown", r.optString("outcome"));
        assertEquals(r.toString(), "internal_error", r.optString("error_code"));
        assertFalse(r.toString(), r.has("submit_sent"));
    }

    @Test public void aStoppedSubmitLetsTheOtherClientGoOnBeforeItReadsTheScreen() throws Exception {
        ReentrantLock turns = ReflectionHelpers.getField(a.service, "gestureLock");
        long[] free = {0};
        Keyboard[] k = new Keyboard[1];
        submitScreen(true, () -> {
            k[0].silent = true;
            // What comes in its place has another key.
            after(200, () -> {
                keyboardOf(MAIL, android.text.InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_NEXT);
                turns.lock();
                free[0] = SystemClock.uptimeMillis();
                turns.unlock();
            });
        });
        k[0] = keyboardOf(MAIL);
        JSONObject r = dispatch("type", "{\"target\":{\"editable\":true},\"text\":\"hi\",\"submit\":true}");
        long done = SystemClock.uptimeMillis();
        for (Thread t : later) t.join(5000);
        assertEquals(r.toString(), "ime_changed", r.optString("submit_reason"));
        assertTrue(r.getString("hint").contains("submit:true") && r.has("screen"));
        assertTrue("free " + (done - free[0]) + " ms before the answer", done - free[0] > 100);
        assertTrue(k[0].commits.isEmpty());
    }

    // ---------------------------------------------------------------- split screen

    private Node leftField, rightField;
    private AccessibilityWindowInfo left, right;

    /**
     * Two apps side by side, each a text field that has the focus in its own window; the right
     * one is in front. What a window hands out here is a copy, so only sent tells what arrived.
     */
    private void split(String leftPkg, String rightPkg, String leftText, String rightText) {
        a.clear();
        leftField = field(leftPkg, 0, 0, 160, 470, leftText);
        rightField = field(rightPkg, 160, 0, 320, 470, rightText);
        left = a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Left", new Rect(0, 0, 160, 470), leftField);
        right = a.app("Right", rightField);
        shadowOf(right).setBoundsInScreen(new Rect(160, 0, 320, 470));
        // Android asks only sealed nodes, the kind it hands out, for the field that has the focus.
        for (Node n : new Node[] {leftField, rightField}) {
            ReflectionHelpers.callInstanceMethod(n.info, "setSealed",
                    ReflectionHelpers.ClassParameter.from(boolean.class, true));
        }
        for (Node n : new Node[] {leftField, rightField}) {
            shadowOf(n.info).setOnPerformActionListener((action, args) -> {
                if (action == AccessibilityNodeInfo.ACTION_SET_TEXT) {
                    String s = args.getCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE).toString();
                    sent.add((n == leftField ? "left: " : "right: ") + s);
                    return true;
                }
                sent.add((n == leftField ? "left: " : "right: ") + "action " + action);
                return true;
            });
        }
    }

    @Test public void typesIntoTheNamedWindowOnly() throws Exception {
        split(MAIL, "com.example.chat", "left text", "right text");
        JSONObject r = dispatch("type", "{\"text\":\"for the left\",\"window\":\"left\"}");
        assertEquals(r.toString(), "sent", r.optString("outcome"));
        assertEquals("left text", r.getString("value_before"));
        assertEquals("the tree is the window's own", left.getId(),
                r.getJSONObject("screen").getJSONObject("window").getInt("id"));
        dispatch("type", "{\"text\":\"for the right\",\"window\":\"right\"}");
        dispatch("type", "{\"text\":\"in front\"}");
        assertEquals("[left: for the left, right: for the right, right: in front]", sent.toString());

        // A field that is in the other window is refused, not typed into.
        JSONObject screen = a.service.captureScreen(new JSONObject("{\"window\":\"right\",\"format\":\"json\"}"));
        int id = screen.getJSONArray("nodes").getJSONObject(0).getInt("node_id");
        refused("{\"node_id\":" + id + ",\"text\":\"x\",\"window\":\"left\"}", "invalid_args");
        refused("{\"target\":{\"text\":\"right text\"},\"text\":\"x\",\"window\":\"left\"}", "no_match");
        refused("{\"text\":\"x\",\"window\":\"bottom\"}", "window_not_found");
    }

    @Test public void aWindowWithoutAFocusedFieldIsNotTypedInto() throws Exception {
        split(MAIL, "com.example.chat", "left text", "right text");
        ReflectionHelpers.callInstanceMethod(leftField.info, "setSealed",
                ReflectionHelpers.ClassParameter.from(boolean.class, false));
        leftField.info.setFocused(false);
        ReflectionHelpers.callInstanceMethod(leftField.info, "setSealed",
                ReflectionHelpers.ClassParameter.from(boolean.class, true));
        JSONObject r = dispatch("type", "{\"text\":\"x\",\"window\":\"left\"}");
        assertEquals(r.toString(), "no_focused_field", r.optString("error_code"));
        assertEquals("not_sent", r.getString("outcome"));
        int id = r.getJSONArray("candidates").getJSONObject(0).getInt("node_id");
        assertTrue(sent.toString(), sent.isEmpty());
        r = dispatch("type", "{\"node_id\":" + id + ",\"text\":\"x\",\"window\":\"left\"}");
        assertEquals("a candidate can be typed into: " + r, "sent", r.optString("outcome"));
        assertTrue(sent.toString(), sent.contains("left: x") && !sent.toString().contains("right"));
    }

    /** Records what goes through the keyboard's connection; it shows the text of the right field. */
    private static final class Keyboard implements ImeEditor.Connection {
        final List<String> commits = new ArrayList<>();
        String value = "same";
        Runnable onCommit, onRead, onSubmit;
        /** The app has closed the connection, or never answers. */
        volatile boolean silent;
        /** Open, but the app never gives the text. */
        volatile boolean mute;
        /** What the framework may do in a call on the connection: nobody has thought of it. */
        volatile Error broken;
        int reads;
        /** Where the cursor is and text goes in; -1 when all of it is selected. */
        int cursor = -1;
        public boolean open() {
            if (broken != null) throw broken;
            return !silent;
        }
        public SurroundingText read(int limit) {
            reads++;
            if (silent || mute || broken != null) return null;
            Runnable r = onRead;
            onRead = null;
            if (r != null) r.run();
            return new SurroundingText(value, Math.max(cursor, 0), cursor < 0 ? value.length() : cursor, 0);
        }
        public void selectAll() {}
        public void select(int start, int end) {}
        public void commit(String text) {
            commits.add(text);
            if (cursor >= 0) {
                value = value.substring(0, cursor) + text + value.substring(cursor);
                cursor += text.length();
            }
            if (onCommit != null) onCommit.run();
        }
        public void submit(int action) {
            commits.add("submit");
            if (onSubmit != null) onSubmit.run();
        }
        public void sendKey(android.view.KeyEvent event) {
            if (event.getAction() == android.view.KeyEvent.ACTION_DOWN) commits.add("key " + event.getKeyCode());
        }
    }

    private Keyboard keyboardOf(String pkg) {
        return keyboardOf(pkg, android.text.InputType.TYPE_CLASS_TEXT, EditorInfo.IME_ACTION_SEND);
    }

    private Keyboard keyboardOf(String pkg, int inputType, int action) {
        EditorInfo info = new EditorInfo();
        info.packageName = pkg;
        info.inputType = inputType;
        info.imeOptions = action;
        Keyboard k = new Keyboard();
        ReflectionHelpers.setField(a.service, "currentEditor", new ImeEditor(info, k));
        return k;
    }

    /**
     * A field that only takes text from the keyboard cannot be filled while the keyboard is
     * another window's: nothing goes out, least of all to the window that has the keyboard.
     */
    @Test public void theKeyboardOfAnotherWindowIsNeverUsed() throws Exception {
        for (String rightPkg : new String[] {"com.example.chat", MAIL}) {
            // Both fields show the same text, so the text alone does not tell them apart.
            split(MAIL, rightPkg, "same", "same");
            for (Node n : new Node[] {leftField, rightField}) {
                shadowOf(n.info).setOnPerformActionListener((action, args) -> false);
            }
            Keyboard k = keyboardOf(rightPkg);
            // The left window has the focus by now, but the keyboard's session is still the right one's.
            shadowOf(right).setFocused(false);
            shadowOf(left).setFocused(true);
            JSONObject r = dispatch("type", "{\"text\":\"x\",\"window\":\"left\"}");
            assertEquals(r.toString(), "set_text_failed", r.optString("error_code"));
            assertEquals("not_sent", r.getString("outcome"));
            assertTrue(rightPkg + ": " + k.commits, k.commits.isEmpty());
            assertTrue(r.toString(), r.getString("error").contains(rightPkg.equals(MAIL)
                    ? "the other window of the same app" : "not in its window"));
        }
    }

    /** The other client's action came in between and took the keyboard to its own window. */
    @Test public void theKeyboardIsFetchedBackForItsField() throws Exception {
        for (boolean late : new boolean[] {false, true}) keyboardIsFetchedBack(late);
    }

    /** @param late Android still opens the other client's editor when the text is about to go out */
    private void keyboardIsFetchedBack(boolean late) throws Exception {
        a.clear();
        split("com.example.chat", MAIL, "same", "same");
        Keyboard mine = keyboardOf(MAIL);
        Object session = ReflectionHelpers.getField(a.service, "currentEditor");
        Keyboard theirs = keyboardOf("com.example.chat");
        Object other = ReflectionHelpers.getField(a.service, "currentEditor");
        shadowOf(rightField.info).setOnPerformActionListener((action, args) -> {
            boolean back = action == AccessibilityNodeInfo.ACTION_FOCUS;
            shadowOf(right).setFocused(back);
            shadowOf(left).setFocused(!back);
            ReflectionHelpers.setField(a.service, "currentEditor", back ? session : other);
            return false;
        });
        if (late) mine.onRead = () -> {
            shadowOf(right).setFocused(false);
            ReflectionHelpers.setField(a.service, "currentEditor", other);
        };
        JSONObject r = dispatch("type", "{\"text\":\"x\",\"window\":\"right\"}");
        assertEquals(r.toString(), "ime_commit", r.optString("method"));
        assertEquals("[x]", mine.commits.toString());
        assertTrue(theirs.commits.isEmpty());
    }

    /** at_cursor beside a second client: the keyboard comes back to the field with its cursor where it was, or nothing is typed. */
    @Test public void atCursorTypesInItsOwnWindowOnly() throws Exception {
        for (boolean comes : new boolean[] {true, false}) {
            split("com.example.chat", MAIL, "same", "same");
            Keyboard mine = keyboardOf(MAIL);
            mine.cursor = 2;
            Object session = ReflectionHelpers.getField(a.service, "currentEditor");
            Keyboard theirs = keyboardOf("com.example.chat");
            theirs.cursor = 1;
            Object other = ReflectionHelpers.getField(a.service, "currentEditor");
            Runnable steal = () -> {
                shadowOf(right).setFocused(false);
                shadowOf(left).setFocused(true);
                ReflectionHelpers.setField(a.service, "currentEditor", other);
            };
            steal.run();
            shadowOf(rightField.info).setOnPerformActionListener((action, args) -> {
                if (!comes || action != AccessibilityNodeInfo.ACTION_FOCUS) return false;
                shadowOf(left).setFocused(false);
                shadowOf(right).setFocused(true);
                ReflectionHelpers.setField(a.service, "currentEditor", session);
                return true;
            });
            mine.onCommit = steal;
            JSONObject r = dispatch("type", "{\"text\":\"XY\",\"at_cursor\":true,\"window\":\"right\"}");
            assertTrue(theirs.commits.toString(), theirs.commits.isEmpty());
            if (comes) {
                assertEquals(r.toString(), "[XY]", mine.commits.toString());
                assertEquals("saXYme", mine.value);
                assertEquals(r.toString(), "sent", r.getString("outcome"));
                assertEquals("ime_insert", r.getString("method"));
            } else {
                assertEquals(r.toString(), "not_sent", r.getString("outcome"));
                assertEquals("at_cursor_unsupported", r.getString("error_code"));
                assertTrue(mine.commits.isEmpty());
            }
        }
    }

    /**
     * Two clients take turns with the keyboard: Android lists the new focus a moment after the keyboard has
     * moved, and the other client can take it again between the text and the submit.
     */
    @Test public void theKeyboardIsWaitedForAndFetchedBackForTheSubmit() throws Exception {
        split("com.example.chat", MAIL, "same", "same");
        Keyboard mine = keyboardOf(MAIL);
        Object session = ReflectionHelpers.getField(a.service, "currentEditor");
        Keyboard theirs = keyboardOf("com.example.chat");
        Object other = ReflectionHelpers.getField(a.service, "currentEditor");
        Runnable steal = () -> {
            shadowOf(right).setFocused(false);
            shadowOf(left).setFocused(true);
            ReflectionHelpers.setField(a.service, "currentEditor", other);
        };
        List<Thread> late = new ArrayList<>();
        shadowOf(rightField.info).setOnPerformActionListener((action, args) -> {
            if (action != AccessibilityNodeInfo.ACTION_FOCUS) return false;
            ReflectionHelpers.setField(a.service, "currentEditor", session);
            long at = SystemClock.uptimeMillis() + 200;
            Thread t = new Thread(() -> {
                while (SystemClock.uptimeMillis() < at) Thread.yield();
                shadowOf(left).setFocused(false);
                shadowOf(right).setFocused(true);
            });
            late.add(t);
            t.start();
            return true;
        });
        ReentrantLock turns = ReflectionHelpers.getField(a.service, "gestureLock");
        Thread next = new Thread(() -> {
            turns.lock();
            try {
                steal.run();
            } finally {
                turns.unlock();
            }
        });
        // The other client is next in line, right after the text.
        mine.onCommit = () -> {
            ReflectionHelpers.callInstanceMethod(rightField.info, "setSealed", ReflectionHelpers.ClassParameter.from(boolean.class, false));
            rightField.text("x");
            mine.value = "x";
            next.start();
            while (!turns.hasQueuedThread(next)) Thread.yield();
        };
        steal.run();
        JSONObject r = dispatch("type", "{\"target\":{\"editable\":true},\"text\":\"x\",\"submit\":true}");
        for (Thread t : late) t.join(5000);
        assertEquals(r.toString(), "ime_commit", r.optString("method"));
        assertTrue(r.toString(), r.optBoolean("submit_sent"));
        assertEquals("[x, submit]", mine.commits.toString());
        assertTrue(theirs.commits.toString(), theirs.commits.isEmpty());
        assertEquals(2, late.size());
    }

    /** The connection is closed while Android still names it: nothing was typed, and the next one is there soon. */
    @Test public void theTextWaitsForTheConnectionThatIsOpen() throws Exception {
        for (boolean ever : new boolean[] {true, false}) {
            split("com.example.chat", MAIL, "same", "same");
            shadowOf(rightField.info).setOnPerformActionListener((action, args) -> false);
            Keyboard old = keyboardOf(MAIL);
            old.silent = true;
            Keyboard[] next = new Keyboard[1];
            if (ever) after(200, () -> next[0] = keyboardOf(MAIL));
            long at = SystemClock.uptimeMillis();
            JSONObject r = dispatch("type", "{\"text\":\"x\",\"window\":\"right\"}");
            for (Thread t : later) t.join(5000);
            later.clear();
            assertTrue(old.commits.isEmpty());
            if (ever) {
                assertEquals(r.toString(), "ime_commit", r.optString("method"));
                assertEquals("[x]", next[0].commits.toString());
            } else {
                assertEquals(r.toString(), "ime_text_unavailable", r.optString("error_code"));
                assertEquals("not_sent", r.getString("outcome"));
                assertTrue("the other client is not held up for long", SystemClock.uptimeMillis() - at < 1500);
            }
        }
    }

    // ---------------------------------------------------------------- keys

    /** The left window's field gets the keyboard with the focus. */
    private Keyboard keysForTheLeft(String leftPkg, String rightPkg) {
        split(leftPkg, rightPkg, "left text", "right text");
        Keyboard mine = keyboardOf(leftPkg);
        Object session = ReflectionHelpers.getField(a.service, "currentEditor");
        shadowOf(leftField.info).setOnPerformActionListener((action, args) -> {
            if (action != AccessibilityNodeInfo.ACTION_FOCUS) return false;
            shadowOf(right).setFocused(false);
            shadowOf(left).setFocused(true);
            ReflectionHelpers.setField(a.service, "currentEditor", session);
            return true;
        });
        return mine;
    }

    /** Right after phone_type the old connection can still be the one that Android names. */
    @Test public void aKeyWaitsForTheConnectionThatIsOpen() throws Exception {
        for (boolean ever : new boolean[] {true, false}) {
            submitScreen(false, () -> { });
            Keyboard old = keyboardOf(MAIL);
            old.silent = true;
            Keyboard[] next = new Keyboard[1];
            if (ever) after(200, () -> next[0] = keyboardOf(MAIL));
            JSONObject r = dispatch("key", "{\"key\":\"backspace\"}");
            for (Thread t : later) t.join(5000);
            later.clear();
            assertEquals(r.toString(), "sent", r.optString("outcome"));
            // One that never tells anything gets its key as before.
            assertEquals((ever ? next[0] : old).commits.toString(), "[key 67]", (ever ? next[0] : old).commits.toString());
            assertEquals(!ever, !old.commits.isEmpty());
        }
    }

    @Test public void aKeyGoesToTheNamedWindowOnly() throws Exception {
        Keyboard mine = keysForTheLeft("com.example.chat", MAIL), theirs = keyboardOf(MAIL);
        JSONObject r = dispatch("key", "{\"key\":\"backspace\",\"repeat\":2,\"window\":\"left\"}");
        assertEquals(r.toString(), "sent", r.optString("outcome"));
        assertEquals(2, r.getInt("sent_count"));
        assertEquals("[key 67, key 67]", mine.commits.toString());
        assertEquals("asked once, before the first key", 1, mine.reads);
        assertEquals("the tree is the window's own", left.getId(), r.getJSONObject("screen").getJSONObject("window").getInt("id"));
        r = dispatch("key", "{\"key\":\"dpad_left\",\"window\":\"left\",\"return_tree\":false}");
        assertEquals(r.toString(), "ime_key", r.optString("method"));
        assertEquals("[key 67, key 67, key 21]", mine.commits.toString());
        assertTrue(theirs.commits.toString(), theirs.commits.isEmpty());
        ReentrantLock turns = ReflectionHelpers.getField(a.service, "gestureLock");
        assertFalse(turns.isLocked());
    }

    @Test public void aKeyIsRefusedWhenItsWindowCannotTakeIt() throws Exception {
        // The keyboard stays in the other window.
        Keyboard mine = keysForTheLeft("com.example.chat", MAIL), theirs = keyboardOf(MAIL);
        shadowOf(leftField.info).setOnPerformActionListener((action, args) -> false);
        JSONObject r = dispatch("key", "{\"key\":\"backspace\",\"window\":\"left\"}");
        assertEquals(r.toString(), "not_sent", r.optString("outcome"));
        assertTrue(r.toString(), r.getString("hint").contains("Tap the field in this window"));
        // Two windows of one app: the keyboard could be in either.
        for (Keyboard k : new Keyboard[] {mine, theirs}) assertTrue(k.commits.isEmpty());
        mine = keysForTheLeft(MAIL, MAIL);
        r = dispatch("key", "{\"key\":\"backspace\",\"window\":\"left\"}");
        assertEquals(r.toString(), "no_focused_field", r.optString("error_code"));
        assertTrue(r.toString(), r.getString("hint").contains("alone"));
        assertTrue(mine.commits.isEmpty());
        // No field has the focus in that window: neither the other window nor the whole screen gets the key.
        split("com.example.chat", MAIL, "left text", "right text");
        ReflectionHelpers.callInstanceMethod(leftField.info, "setSealed", ReflectionHelpers.ClassParameter.from(boolean.class, false));
        leftField.info.setFocused(false);
        ReflectionHelpers.callInstanceMethod(leftField.info, "setSealed", ReflectionHelpers.ClassParameter.from(boolean.class, true));
        theirs = keyboardOf(MAIL);
        for (String key : new String[] {"backspace", "dpad_down"}) {
            r = dispatch("key", "{\"key\":\"" + key + "\",\"window\":\"left\"}");
            assertEquals(r.toString(), "no_focused_field", r.optString("error_code"));
            assertEquals(r.toString(), "dpad_down".equals(key), r.optString("hint").contains("without window. If that is busy"));
        }
        r = dispatch("key", "{\"key\":\"dpad_center\",\"window\":\"left\"}");
        assertEquals(r.toString(), "invalid_args", r.optString("error_code"));
        assertTrue(theirs.commits.isEmpty());
        assertTrue(shadowOf(a.service).getGlobalActionsPerformed().isEmpty());
        assertEquals("sent", dispatch("key", "{\"key\":\"backspace\",\"window\":\"right\"}").optString("outcome"));
        assertEquals("[key 67]", theirs.commits.toString());
    }

    /** A tap opens a screen that gives its field the focus by itself, a moment after the tap has been answered. */
    @Test public void theFieldOfAScreenThatATapOpensGetsTheMomentItTakes() throws Exception {
        for (String params : new String[] {"{\"text\":\"hi\",\"return_tree\":false}", "{\"key\":\"enter\",\"return_tree\":false}"}) {
            String action = params.contains("key") ? "key" : "type";
            for (boolean comes : new boolean[] {true, false}) {
                ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(2100));
                sent.clear();
                Node open = Node.of(MAIL, "android.widget.Button", 0, 0, 100, 60).click().text("New mail");
                Keyboard[] k = new Keyboard[1];
                shadowOf(open.info).setOnPerformActionListener((id, args) -> {
                    if (comes) after(300, () -> {
                        submitScreen(false, () -> sent.add("typed"));
                        k[0] = keyboardOf(MAIL);
                    });
                    return true;
                });
                // Android asks only sealed nodes, the kind it hands out, for the field that has the focus.
                ReflectionHelpers.callInstanceMethod(open.info, "setSealed", ReflectionHelpers.ClassParameter.from(boolean.class, true));
                a.clear().app("Mail", open);
                ReflectionHelpers.setField(a.service, "currentEditor", null);
                long at = SystemClock.uptimeMillis();
                // Nobody has sent anything: no reason to wait.
                JSONObject r = dispatch(action, params);
                assertEquals(r.toString(), "no_focused_field", r.optString("error_code"));
                assertTrue(action + " took " + (SystemClock.uptimeMillis() - at), SystemClock.uptimeMillis() - at < 700);

                r = dispatch("click", "{\"text\":\"New mail\",\"return_tree\":false,\"settle\":\"none\"}");
                assertEquals(r.toString(), "sent", r.optString("outcome"));
                at = SystemClock.uptimeMillis();
                r = dispatch(action, params);
                for (Thread t : later) t.join(5000);
                later.clear();
                assertEquals(r.toString(), comes ? "" : "no_focused_field", r.optString("error_code"));
                if (!comes) assertTrue(action + " took " + (SystemClock.uptimeMillis() - at), SystemClock.uptimeMillis() - at >= 700);
                else if (action.equals("key")) assertEquals("[key 66]", k[0].commits.toString());
                else assertEquals("[typed]", sent.toString());
            }
        }
        // A d-pad key without a field is for the whole screen, right after a tap too.
        dispatch("click", "{\"text\":\"New mail\",\"return_tree\":false,\"settle\":\"none\"}");
        long at = SystemClock.uptimeMillis();
        JSONObject r = dispatch("key", "{\"key\":\"dpad_down\",\"return_tree\":false,\"settle\":\"none\"}");
        assertEquals(r.toString(), "global_dpad", r.optString("method"));
        assertTrue(SystemClock.uptimeMillis() - at < 700);
    }

    /** Another client moving the focus while the text goes through the keyboard would cut it in half. */
    @Test public void typingThroughTheKeyboardTakesItsTurn() throws Exception {
        split("com.example.chat", MAIL, "left text", "same");
        Keyboard k = keyboardOf(MAIL);
        ReentrantLock turns = ReflectionHelpers.getField(a.service, "gestureLock");
        Thread other = new Thread(() -> {
            turns.lock();
            try {
                Thread.sleep(60_000);
            } catch (InterruptedException done) {
                turns.unlock();
            }
        });
        // The other client's gesture comes between the refused text and the keyboard write.
        shadowOf(rightField.info).setOnPerformActionListener((action, args) -> {
            if (action == AccessibilityNodeInfo.ACTION_SET_TEXT && other.getState() == Thread.State.NEW) {
                other.start();
                while (!turns.hasQueuedThread(other)) Thread.yield();
            }
            return false;
        });
        JSONObject r = dispatch("type", "{\"text\":\"x\",\"window\":\"right\"}");
        assertEquals(r.toString(), "busy", r.optString("error_code"));
        assertEquals("not_sent", r.getString("outcome"));
        assertTrue(k.commits.isEmpty());
        other.interrupt();
        other.join(5000);
        r = dispatch("type", "{\"text\":\"x\",\"window\":\"right\"}");
        assertEquals(r.toString(), "ime_commit", r.optString("method"));
        assertEquals("[x]", k.commits.toString());
    }

    /** A list that a page opens while the keyboard comes up is moved once more, and Chrome tells its first place from then on. */
    @Test public void aFieldWithChoicesGetsItsTextWhenTheKeyboardIsUp() throws Exception {
        for (String role : new String[] {"textFieldWithComboBox", "textField"}) {
            sent.clear();
            Node field = Node.of("com.sec.android.app.sbrowser", "android.widget.EditText", 0, 300, 320, 340).edit().hint("Movie");
            field.inputType(android.text.InputType.TYPE_CLASS_TEXT).info.getExtras().putCharSequence("AccessibilityNodeInfo.chromeRole", role);
            field.info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT);
            a.clear().app("Page", field);
            AccessibilityWindowInfo keyboard = a.window(AccessibilityWindowInfo.TYPE_INPUT_METHOD, "Keyboard", new Rect(),
                    Node.of("org.keyboard", "FrameLayout", 0, 280, 320, 470));
            AtomicBoolean up = new AtomicBoolean(), done = new AtomicBoolean();
            shadowOf(field.info).setOnPerformActionListener((action, args) -> {
                if (action == AccessibilityNodeInfo.ACTION_FOCUS) {
                    field.focus();
                    long at = SystemClock.uptimeMillis() + 400;
                    new Thread(() -> {
                        while (SystemClock.uptimeMillis() < at) {
                            if (done.get()) return;
                            Thread.yield();
                        }
                        field.info.setBoundsInScreen(new Rect(0, 100, 320, 140));
                        shadowOf(keyboard).setBoundsInScreen(new Rect(0, 280, 320, 470));
                        up.set(true);
                    }).start();
                }
                if (action == AccessibilityNodeInfo.ACTION_SET_TEXT) {
                    sent.add(up.get() ? "up" : "coming");
                    field.text("godf");
                }
                return true;
            });
            JSONObject r = dispatch("type", "{\"target\":{\"hint\":\"Movie\"},\"text\":\"godf\",\"return_tree\":false}");
            done.set(true);
            assertEquals(r.toString(), "sent", r.optString("outcome"));
            assertEquals(role, role.equals("textField") ? "[coming]" : "[up]", sent.toString());
        }
    }

    /** A bank fills an amount from the cents: 1500 makes 15,00, and that must not be sent. */
    @Test public void anAmountIsNotAHundredTimesAsMuch() throws Exception {
        List<String> want = new ArrayList<>(), got = new ArrayList<>();
        for (String[] t : new String[][] {
                {"0,00 €", "1500", "15,00 €", "false"}, {"0,00 €", "5", "0,05 €", "false"}, {"R$ 0,00", "250", "R$ 2,50", "false"},
                {"1 kg", "15", "1,5 kg", "false"}, {"0,000 kg", "50", "0,050 kg", "false"}, {"1 234,00 €", "5", "5 €", "false"}, {"0 €", "1500", "1,500 €", "true"}, {"1 m", "1234567.5", "1,234,567.5 m", "true"},
                {"₹ 1", "1234567", "₹ 12,34,567", "true"}, {"00, minutes", "7", "07, minutes", "true"}, {"1 kg", "1,5", "1,5 kg", "true"},
                {"", "1500", "1,500", "true"}, {"100", "1500", "1,500", "true"}, {"1,500", "1500", "1,500", "true"}, {"", "1500", "15,00", "false"},
                {"0,00", "1500", "15,00", "false"}, {"0,000 kg", "1234", "1,234 kg", "false"}, {"", "007", "7", "false"},
                {"", "1500", "1,500원", "true"}, {"", "1500", "₩1,500", "true"}, {"", "1500", "15,00 €", "false"}, {"", "15", "15 Main St", "false"}}) {
            TestApp.reset();
            A11y.reset();
            a = new A11y();
            PhoneAccessibilityService.instance = a.service;
            rpc = new RpcDispatcher(a.service);
            boolean[] submitted = {false};
            Node field = Node.of("com.example.bank", "android.widget.EditText", 0, 0, 320, 200).edit().focus().text(t[0]);
            field.info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT);
            field.info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER);
            shadowOf(field.info).setOnPerformActionListener((action, args) -> {
                if (action == AccessibilityNodeInfo.ACTION_SET_TEXT) field.text(t[2]);
                if (action == AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId()) submitted[0] = true;
                return true;
            });
            a.app("Bank", field);
            JSONObject r = dispatch("type", new JSONObject().put("target", new JSONObject().put("editable", true))
                    .put("text", t[1]).put("submit", true).put("return_tree", false).toString());
            String said = t[0] + " + " + t[1] + " = " + t[2] + ": value_matches ";
            want.add(said + t[3] + ", submitted " + t[3]);
            got.add(said + r.opt("value_matches") + ", submitted " + submitted[0]);
        }
        assertEquals(String.join("\n", want), String.join("\n", got));
    }
}
