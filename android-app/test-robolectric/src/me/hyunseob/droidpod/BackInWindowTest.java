package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.KeyguardManager;
import android.graphics.Rect;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/**
 * Back with a window, two apps side by side: Android sends it to the window that has the focus, so the app that was
 * named gets that first, and an answer never says sent for a back that went to the other app.
 */
@RunWith(RobolectricTestRunner.class)
@Config(shadows = {SlowApps.Window.class, SlowApps.View.class, SlowApps.Service.class})
public class BackInWindowTest {
    private static final int APP = AccessibilityWindowInfo.TYPE_APPLICATION;
    private static final String NOTES = "com.example.notes", WEB = "com.example.web";
    /** From where to where they reach on the screen. */
    private static final int[] LEFT = {0, 158}, RIGHT = {162, 320}, FULL = {0, 320};

    /** One window of the made-up screen. */
    private static final class Win {
        final int id, type;
        final String pkg, title;
        final Rect at;

        Win(int id, String pkg, String title, int... across) {
            this(id, pkg, title, new Rect(across[0], 0, across[1], 470));
        }

        Win(int id, String pkg, String title, Rect at) {
            this.id = id;
            this.type = pkg.isEmpty() ? AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER
                    : pkg.equals("keyboard") ? AccessibilityWindowInfo.TYPE_INPUT_METHOD : APP;
            this.pkg = pkg;
            this.title = title;
            this.at = at;
        }
    }

    /** Its screen changes by itself: what is due happens at the next look at the windows. */
    public static final class Phone extends PhoneAccessibilityService {
        final List<Win> wins = new ArrayList<>();
        int focused;
        /** Whether a window that is asked for the focus gets it. */
        boolean refuses;
        /** What else happens when a window gets it. */
        Runnable onFocus = () -> { };
        final List<Object[]> later = new ArrayList<>();

        void in(long ms, Runnable change) {
            later.add(new Object[] {SystemClock.uptimeMillis() + ms, change});
        }

        @Override public synchronized List<AccessibilityWindowInfo> getWindows() {
            for (Object[] due : new ArrayList<>(later)) {
                if ((long) due[0] > SystemClock.uptimeMillis()) continue;
                later.remove(due);
                ((Runnable) due[1]).run();
            }
            List<AccessibilityWindowInfo> out = new ArrayList<>();
            for (Win w : wins) {
                AccessibilityWindowInfo info = AccessibilityWindowInfo.obtain();
                shadowOf(info).setId(w.id);
                shadowOf(info).setType(w.type);
                shadowOf(info).setTitle(w.title);
                shadowOf(info).setBoundsInScreen(w.at);
                shadowOf(info).setFocused(w.id == focused);
                shadowOf(info).setActive(w.id == focused);
                if (w.type == APP) {
                    Node root = Node.of(w.pkg, "FrameLayout", w.at.left, w.at.top, w.at.right, w.at.bottom)
                            .add(Node.of(w.pkg, "Button", w.at.left + 10, w.at.top + 20, w.at.right - 10, w.at.top + 60).text(w.title).click());
                    shadowOf(root.info).setOnPerformActionListener((action, args) -> {
                        assertEquals("only what changes nothing in the app", AccessibilityNodeInfo.ACTION_CLEAR_SELECTION, action);
                        if (!refuses) in(30, () -> {
                            focused = w.id;
                            onFocus.run();
                        });
                        return true;
                    });
                    shadowOf(info).setRoot(root.info);
                    root.into(info);
                    if (w.id == focused) shadowOf(this).setRootInActiveWindow(root.info);
                }
                out.add(info);
            }
            return out;
        }

        void close(int id) {
            wins.removeIf(w -> w.id == id);
        }

        /** Instead of the window id another one of its app. */
        void turns(int id, int into, String title) {
            for (int i = 0; i < wins.size(); i++) {
                if (wins.get(i).id == id) wins.set(i, new Win(into, wins.get(i).pkg, title, wins.get(i).at));
            }
            if (focused == id) focused = into;
        }

        /** The app of the window leaves, the other one gets the whole screen and the focus. */
        void leaves(int id) {
            wins.removeIf(w -> w.id == id || w.type != APP);
            Win w = wins.get(0);
            wins.set(0, new Win(w.id, w.pkg, w.title, FULL));
            focused = w.id;
        }
    }

    private static final int PAGE = 11, NOTE = 21, LIST = 20, KEYS = 30;
    private Phone phone;
    private RpcDispatcher rpc;
    /** The windows that got a back. */
    private final List<Integer> got = new ArrayList<>();
    /** What happens in the moment the back goes out, before it reaches a window. */
    private Runnable justBefore;
    /** What back does to the page. */
    private Runnable pageCloses;

    @Before public void setup() throws Exception {
        TestApp.reset();
        A11y.reset();
        SlowApps.reset();
        TestApp.prefs().edit().putBoolean(Prefs.KEY_SENSITIVE_GUARD, true).putString(Prefs.KEY_GUARD_APPS, "com.x8bit.bitwarden").commit();
        phone = (Phone) new A11y(Phone.class).service;
        PhoneAccessibilityService.instance = phone;
        rpc = new RpcDispatcher(phone);
        SlowApps.startClock();
        scene();
    }

    @After public void clockStands() {
        SlowApps.stopClock();
    }

    /** A page on the left, which was touched last, and an open note on the right. */
    private void scene() {
        got.clear();
        phone.later.clear();
        phone.wins.clear();
        phone.refuses = false;
        phone.wins.add(new Win(PAGE, WEB, "Page", LEFT));
        phone.wins.add(new Win(NOTE, NOTES, "Note", RIGHT));
        phone.wins.add(new Win(5, "", "Divider", 158, 162));
        phone.focused = PAGE;
        justBefore = () -> { };
        pageCloses = () -> phone.leaves(PAGE);
        SlowApps.onGlobalAction(() -> {
            justBefore.run();
            got.add(phone.focused);
            if (phone.focused == NOTE) phone.in(60, () -> phone.turns(NOTE, LIST, "List"));
            if (phone.focused == PAGE) pageCloses.run();
        });
    }

    private JSONObject call(String action, String params) throws Exception {
        long at = SystemClock.uptimeMillis();
        JSONObject r = rpc.dispatch(action, new JSONObject(params), at + 15_000, "test", 0);
        assertTrue(r + " after " + (SystemClock.uptimeMillis() - at), SystemClock.uptimeMillis() - at < 8000);
        assertFalse(r.toString(), "internal_error".equals(r.optString("error_code")));
        return r;
    }

    private JSONObject back(String window) throws Exception {
        return call("global_action", "{\"action\":\"back\",\"window\":" + window + "}");
    }

    private void is(JSONObject r, String outcome, String code, Integer... went) {
        assertEquals(r.toString(), outcome + " " + code, r.optString("outcome") + " " + r.optString("error_code"));
        assertEquals(r.toString(), java.util.Arrays.asList(went), got);
    }

    @Test public void theNamedAppGetsItThoughTheOtherOneWasTouchedLast() throws Exception {
        for (String name : new String[] {"\"" + NOTES + "\"", "\"right\"", "" + NOTE, "{\"slot\":\"right\",\"package\":\"" + NOTES + "\"}"}) {
            scene();
            JSONObject r = back(name);
            is(r, "sent", "", NOTE);
            assertEquals(3, phone.wins.size());
            if (!name.equals("" + NOTE)) assertTrue(name + r, r.getJSONObject("screen").toString().contains("List"));
        }
        // The focus is there already: nobody is asked for it.
        scene();
        phone.focused = NOTE;
        phone.refuses = true;
        is(back("\"right\""), "sent", "", NOTE);
        // Without a window it goes where Android sends it, as before.
        scene();
        is(call("global_action", "{\"action\":\"back\"}"), "sent", "", PAGE);
    }

    @Test public void withoutTheFocusNothingIsSent() throws Exception {
        phone.refuses = true;
        JSONObject r = back("\"right\"");
        is(r, "not_sent", "other_app");
        assertTrue(r.toString(), r.getJSONArray("windows").toString().contains(NOTES));
        // It came, and the owner took it away at once.
        scene();
        phone.in(200, () -> phone.focused = PAGE);
        for (int i = 0; i < 40; i++) phone.in(200 + 20 * i, () -> phone.focused = PAGE);
        r = back("\"right\"");
        assertTrue(r.toString(), "not_sent".equals(r.getString("outcome")) == got.isEmpty());
        assertFalse(r.toString(), "sent".equals(r.getString("outcome")) && !got.contains(NOTE));
    }

    @Test public void aTouchBesideInThatMomentIsNeverAnsweredWithSent() throws Exception {
        back("\"right\""); // the first call of a run can take as long as an app that does not answer
        for (String more : new String[] {"", ",\"return_tree\":false", ",\"settle\":\"none\"", ",\"return_tree\":false,\"settle\":\"none\""}) {
            String call = "{\"action\":\"back\",\"window\":\"right\"" + more + "}";
            // The page stays, one step back in itself.
            scene();
            justBefore = () -> phone.focused = PAGE;
            pageCloses = () -> { };
            JSONObject r = call("global_action", call);
            is(r, "unknown", "other_app", PAGE);
            assertTrue(r.toString(), r.has("windows") && r.has("hint"));
            // The page goes, and the note has the focus again before anybody looks. It is listed until it has faded.
            for (long fades : new long[] {0, 400}) {
                scene();
                justBefore = () -> phone.focused = PAGE;
                pageCloses = () -> {
                    phone.focused = NOTE;
                    phone.in(fades, () -> phone.leaves(PAGE));
                };
                is(call("global_action", call), "unknown", "other_app", PAGE);
            }
            // The note got it, and the owner touched the page a moment later.
            scene();
            justBefore = () -> phone.in(90, () -> phone.focused = PAGE);
            is(call("global_action", call), "sent", "", NOTE);
            // A menu goes when somebody touches beside it: its app is there, and got nothing.
            scene();
            phone.wins.add(0, new Win(30, NOTES, "Menu", new Rect(200, 30, 310, 200)));
            phone.focused = 30;
            justBefore = () -> {
                phone.close(30);
                phone.focused = PAGE;
            };
            pageCloses = () -> { };
            is(call("global_action", call.replace("right", "floating")), "unknown", "other_app", PAGE);
        }
    }

    @Test public void theFirstPageLeavesTheAppAndTheAnswerShowsWhatIsThere() throws Exception {
        SlowApps.onGlobalAction(() -> {
            got.add(phone.focused);
            phone.in(100, () -> phone.leaves(NOTE));
        });
        JSONObject r = back("\"" + NOTES + "\"");
        is(r, "sent", "", NOTE);
        assertTrue(r.toString(), r.getBoolean("window_gone") && r.getBoolean("app_changed"));
        String windows = r.getJSONArray("windows").toString();
        assertTrue(windows, windows.contains(WEB) && !windows.contains(NOTES));
    }

    @Test public void aDialogOfTheAppIsItsWindow() throws Exception {
        for (boolean focused : new boolean[] {true, false}) {
            scene();
            phone.wins.add(0, new Win(30, NOTES, "Delete?", new Rect(180, 150, 300, 300)));
            phone.focused = focused ? 30 : PAGE;
            SlowApps.onGlobalAction(() -> {
                got.add(phone.focused);
                phone.close(phone.focused);
                phone.focused = NOTE;
            });
            is(back("{\"slot\":\"floating\",\"package\":\"" + NOTES + "\"}"), "sent", "", 30);
        }
    }

    @Test public void twoWindowsOfOneAppAreTwo() throws Exception {
        phone.wins.set(0, new Win(PAGE, NOTES, "Page", LEFT));
        is(back("\"right\""), "sent", "", NOTE);
        scene();
        phone.wins.set(0, new Win(PAGE, NOTES, "Page", LEFT));
        is(back("\"" + NOTES + "\""), "not_sent", "ambiguous_window");
        scene();
        phone.wins.set(0, new Win(PAGE, NOTES, "Page", LEFT));
        justBefore = () -> phone.focused = PAGE;
        pageCloses = () -> { };
        is(back("\"right\""), "unknown", "other_app", PAGE);
    }

    @Test public void aPlaceStandsForTheAppThatWasThere() throws Exception {
        String told = NOTE + "," + NOTES + ",0,0,158,470;" + PAGE + "," + WEB + ",162,0,320,470";
        JSONObject p = new JSONObject().put("action", "back").put(RpcDispatcher.PARAM_COORDS_APPS, told).put(RpcDispatcher.PARAM_CALLER_ID, "a");
        for (String place : new String[] {"left", "right"}) {
            scene();
            JSONObject r = call("global_action", new JSONObject(p.toString()).put("window", place).toString());
            is(r, "not_sent", "other_app");
            assertTrue(r.toString(), r.has("screen") && r.has("hint"));
            assertEquals("the focus stays where it was", PAGE, phone.focused);
        }
        is(call("global_action", new JSONObject(p.toString()).put("window", NOTES).toString()), "sent", "", NOTE);
        scene();
        String now = PAGE + "," + WEB + ",0,0,158,470;" + LIST + "," + NOTES + ",162,0,320,470";
        is(call("global_action", new JSONObject(p.toString()).put(RpcDispatcher.PARAM_COORDS_APPS, now).put("window", "right").toString()), "sent", "", NOTE);
    }

    @Test public void appsThatHang() throws Exception {
        // The other one: the named app gets its back all the same.
        phone.sensitiveOnScreen();
        SlowApps.takes(WEB, SlowApps.NEVER);
        is(back("\"" + NOTES + "\""), "sent", "", NOTE);
        // The named one has no focus, and nobody can tell whether it would come.
        scene();
        SlowApps.takes(WEB, 0);
        phone.sensitiveOnScreen();
        SlowApps.takes(NOTES, SlowApps.NEVER);
        is(back("\"" + NOTES + "\""), "not_sent", "app_slow");
        // It has the focus: back is a way out of it.
        scene();
        phone.focused = NOTE;
        is(back("\"" + NOTES + "\""), "sent", "", NOTE);
    }

    @Test public void theGuardsLookAtTheAppThatWouldGetIt() throws Exception {
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, WEB).commit();
        assertEquals("a protected app beside", "blocked_app", back("\"right\"").getString("error_code"));
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, NOTES).commit();
        assertEquals("a protected app itself", "blocked_app", back("\"right\"").getString("error_code"));
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, "com.x8bit.bitwarden").commit();
        phone.wins.set(1, new Win(NOTE, BridgeService.PACKAGE, "DroidPod", RIGHT));
        assertEquals("DroidPod", "protected_ui", back("\"right\"").getString("error_code"));
        scene();
        InputPauseGuard.setPaused(phone, true);
        assertEquals("paused", back("\"right\"").getString("error_code"));
        InputPauseGuard.setPaused(phone, false);
        KeyguardManager keyguard = phone.getSystemService(KeyguardManager.class);
        shadowOf(keyguard).setKeyguardLocked(true);
        assertEquals("not_sent", back("\"right\"").getString("outcome"));
        shadowOf(keyguard).setKeyguardLocked(false);
        shadowOf(phone.getSystemService(PowerManager.class)).setIsInteractive(false);
        assertEquals("screen_off", back("\"right\"").getString("error_code"));
        shadowOf(phone.getSystemService(PowerManager.class)).setIsInteractive(true);
        assertEquals("none of them got it: " + got, 0, got.size());
        assertEquals("nor the focus", PAGE, phone.focused);
        is(back("\"right\""), "sent", "", NOTE);
    }

    /** The page is the same after it, and a client that expects to have left it would act on it. */
    @Test public void aBackThatClosedTheKeyboardSaysSo() throws Exception {
        Runnable closes = () -> phone.close(KEYS), nothing = () -> { };
        Object[][] cases = {
            {"", closes, true},
            {",\"window\":\"left\"", closes, true},
            // It stays for the note.
            {",\"window\":\"right\"", closes, true},
            {"", nothing, false},
            {"", (Runnable) () -> { phone.close(KEYS); phone.turns(PAGE, 12, "Start"); }, false},
            {"", (Runnable) () -> { phone.close(KEYS); phone.leaves(PAGE); }, false},
            {",\"return_tree\":false", closes, false},
        };
        for (Object[] c : cases) {
            for (boolean keyboard : new boolean[] {true, false}) {
                scene();
                if (keyboard) phone.wins.add(0, new Win(KEYS, "keyboard", "Keyboard", new Rect(0, 300, 320, 470)));
                SlowApps.onGlobalAction((Runnable) c[1]);
                JSONObject r = call("global_action", "{\"action\":\"back\"" + c[0] + "}");
                String what = c[0] + " " + keyboard + ": " + r;
                assertEquals(what, "sent", r.optString("outcome"));
                assertEquals(what, keyboard && (boolean) c[2], r.optString("hint").contains("closed the keyboard"));
                assertEquals(what, keyboard && (boolean) c[2], r.optString("hint").contains("only if you meant to leave"));
            }
        }
    }

    /** The keyboard of the page leaves when the note gets the focus. Until it has, it takes every back. */
    @Test public void backWaitsUntilTheKeyboardOfTheOtherAppIsGone() throws Exception {
        phone.wins.add(0, new Win(KEYS, "keyboard", "Keyboard", new Rect(0, 300, 320, 470)));
        phone.onFocus = () -> phone.in(300, () -> phone.close(KEYS));
        boolean[] open = {false};
        justBefore = () -> open[0] = phone.wins.stream().anyMatch(w -> w.id == KEYS);
        JSONObject r = back("\"right\"");
        is(r, "sent", "", NOTE);
        assertFalse("the keyboard got it", open[0]);
        assertFalse(r.toString(), r.optString("hint").contains("closed the keyboard"));
        assertTrue(r.toString(), r.getJSONObject("screen").toString().contains("List"));
    }

    @Test public void onlyBackTakesAWindow() throws Exception {
        AtomicInteger went = new AtomicInteger();
        SlowApps.onGlobalAction(went::incrementAndGet);
        for (String action : new String[] {"home", "recents", "notifications", "quick_settings", "dismiss_notifications", "wake", "lock"}) {
            JSONObject r = call("global_action", "{\"action\":\"" + action + "\",\"window\":\"right\"}");
            is(r, "not_sent", "invalid_args");
            assertTrue(r.toString(), r.getString("error").contains("window"));
        }
        assertEquals(0, went.get());
    }
}
