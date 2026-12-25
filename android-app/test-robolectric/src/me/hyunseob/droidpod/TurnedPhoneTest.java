package me.hyunseob.droidpod;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.graphics.Rect;
import android.os.PowerManager;
import android.os.SystemClock;
import android.text.InputType;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityWindowInfo;
import android.view.inputmethod.EditorInfo;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowAccessibilityService.GestureDispatch;
import org.robolectric.shadows.ShadowDisplay;
import org.robolectric.shadows.ShadowPowerManager;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

/** The owner turns or folds the phone between what a client was shown and what it does with it. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class TurnedPhoneTest {
    private static final String BEFORE = "470x320@90";
    private A11y a;
    private AccessibilityWindowInfo app;
    private Thread clock;

    @Before public void setup() {
        TestApp.reset();
        A11y.reset();
        a = new A11y();
        app = a.app("Canvas", Node.of("example.canvas", "FrameLayout", 0, 0, 320, 470)
                .add(Node.of("example.canvas", "Button", 40, 100, 140, 160).text("Go").click()));
        PhoneAccessibilityService.instance = a.service;
        clock = new Thread(() -> {
            long at = System.nanoTime();
            try {
                while (true) {
                    Thread.sleep(5);
                    long t = System.nanoTime();
                    ShadowSystemClock.advanceBy(Duration.ofNanos(t - at));
                    at = t;
                }
            } catch (InterruptedException ignored) {
            }
        });
        clock.start();
    }

    @After public void stop() throws Exception {
        clock.interrupt();
        clock.join();
    }

    private String layout() {
        return ReflectionHelpers.callInstanceMethod(a.service, "layout");
    }

    private static void turn() {
        shadowOf(ShadowDisplay.getDefaultDisplay()).setRotation(1);
    }

    /** One call the way tsfunnel makes it: over the local link, with what it says beside the parameters. */
    private JSONObject call(String action, JSONObject params, String coordsLayout) throws Exception {
        JSONObject req = new JSONObject().put("action", action).put("params", params).put("caller_id", "a");
        if (coordsLayout != null) req.put("coords_layout", coordsLayout);
        return post(req);
    }

    private JSONObject post(JSONObject req) throws Exception {
        BridgeService service = TestApp.service();
        try (ServerSocket server = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))) {
            Thread phone = new Thread(() -> {
                try {
                    while (true) {
                        Socket s = server.accept();
                        new Thread(() -> ReflectionHelpers.callInstanceMethod(service, "handleLocalHttp",
                                ClassParameter.from(Socket.class, s))).start();
                    }
                } catch (java.io.IOException closed) {
                }
            });
            phone.start();
            FutureTask<LocalLink.Answer> task = new FutureTask<>(() -> new LocalLink(TestApp.linkSecret()).call(
                    "http://127.0.0.1:" + server.getLocalPort(), "POST", "/rpc", req.toString().getBytes(StandardCharsets.UTF_8), 1500, 15000));
            int before = gestures().size();
            new Thread(task).start();
            long end = System.currentTimeMillis() + 12000;
            for (int done = before; !task.isDone() && System.currentTimeMillis() < end; Thread.sleep(2)) {
                List<GestureDispatch> g = gestures();
                if (g.size() > done) {
                    g.get(done).callback().onCompleted(g.get(done).description());
                    done++;
                }
            }
            return new JSONObject(new String(task.get(1, TimeUnit.SECONDS).body, StandardCharsets.UTF_8));
        }
    }

    private List<GestureDispatch> gestures() {
        return shadowOf(a.service).getGesturesDispatched();
    }

    private static JSONObject json(String s) throws Exception {
        return new JSONObject(s);
    }

    @Test public void coordinatesFromAnotherLayoutTouchNothing() throws Exception {
        String[][] inputs = {
                {"click", "{'x':90,'y':130}"},
                {"click", "{'x':90,'y':130,'coord_space':'window','window':'example.canvas','long_click':true}"},
                {"scroll", "{'x1':90,'y1':330,'x2':90,'y2':130}"},
                {"drag", "{'x1':90,'y1':330,'x2':90,'y2':130}"},
                {"pinch", "{'scale':2,'center_x':160,'center_y':230}"}};
        for (String[] in : inputs) {
            JSONObject refused = call(in[0], json(in[1]), BEFORE);
            JSONObject res = refused.getJSONObject("result");
            assertEquals(in[1] + res, "stale_screenshot", res.optString("error_code"));
            assertEquals("not_sent", res.getString("outcome"));
            assertTrue(res.getString("error"), res.getString("error").startsWith("The phone was folded or turned since the last screen"));
            assertTrue(res.getJSONObject("screen").getString("tree").contains("Go"));
            assertEquals("the screen of the refusal counts", layout(), refused.optString("layout"));
            assertFalse(refused.has("layout_places"));
            assertEquals(0, gestures().size());
        }
        int sent = 0;
        for (String[] in : inputs) {
            for (String seen : new String[] {null, layout()}) {
                // A client cannot say it itself.
                JSONObject res = call(in[0], json(in[1]).put("return_tree", false).put("settle", "none")
                        .put(RpcDispatcher.PARAM_COORDS_LAYOUT, BEFORE), seen).getJSONObject("result");
                assertEquals(in[1] + res, "sent", res.optString("outcome"));
                assertTrue(gestures().size() > sent);
                sent = gestures().size();
            }
        }
    }

    /** After a turn the halves of a split have other names. Being told so is not being told of the turn. */
    @Test public void anotherRefusalOfOldCoordinatesIsNoLook() throws Exception {
        String args = "{'x':90,'y':130,'window':'nope.app'}";
        JSONObject old = call("click", json(args), BEFORE);
        assertEquals(old.toString(), "window_not_found", old.getJSONObject("result").optString("error_code"));
        assertTrue(old.getJSONObject("result").has("windows"));
        assertFalse("the next try has to be refused as well: " + old, old.has("layout"));
        JSONObject now = call("click", json(args), layout());
        assertEquals("window_not_found", now.getJSONObject("result").optString("error_code"));
        assertEquals(layout(), now.optString("layout"));
        assertEquals(0, gestures().size());
    }

    @Test public void theKeyboardIsNoTurn() throws Exception {
        String before = call("get_tree", new JSONObject(), null).getString("layout");
        a.window(AccessibilityWindowInfo.TYPE_INPUT_METHOD, "Keyboard", new Rect(0, 300, 320, 450), null);
        JSONObject res = call("click", json("{'x':90,'y':130,'return_tree':false}"), before).getJSONObject("result");
        assertEquals(res.toString(), "sent", res.optString("outcome"));
    }

    @Test public void placesFromAnotherLayoutAreNotReadEither() throws Exception {
        for (String[] in : new String[][] {
                {"ocr", "{'region':{'x':1,'y':2,'width':30,'height':40}}"},
                {"get_pixels", "{'points':[{'x':1,'y':2}]}"},
                {"get_pixels", "{'region':{'x':1,'y':2,'width':30,'height':40},'window':'example.canvas','coord_space':'window'}"},
                {"screenshot", "{'crop':{'x':1,'y':2,'width':30,'height':40}}"},
                {"screenshot", "{'center_x':10,'center_y':20,'zoom':2}"}}) {
            JSONObject res = call(in[0], json(in[1]), BEFORE).getJSONObject("result");
            assertEquals(in[1] + res, "stale_screenshot", res.optString("error_code"));
            assertFalse("an input has an outcome, a read has none", res.has("outcome"));
            assertTrue(res.has("screen"));
            assertNotEquals(in[1], "stale_screenshot", call(in[0], json(in[1]), layout()).getJSONObject("result").optString("error_code"));
        }
    }

    @Test public void anAnswerSaysWhichLayoutItShows() throws Exception {
        for (String action : new String[] {"get_tree", "status"}) {
            JSONObject ans = call(action, new JSONObject(), null);
            assertEquals(action, layout(), ans.optString("layout"));
            assertFalse(action, ans.has("layout_places"));
        }
        for (String[] in : new String[][] {{"find", "{'text':'Go'}"}, {"click", "{'text':'Go','return_tree':false}"}}) {
            JSONObject ans = call(in[0], json(in[1]), null);
            assertTrue("shows no whole screen: " + ans, ans.optBoolean("layout_places"));
        }
        assertFalse(call("list_apps", new JSONObject(), null).has("layout"));
    }

    /** Android lists the windows from before for a moment: neither they nor half of them reach a client. */
    @Test public void nothingIsReadInTheMomentOfATurn() throws Exception {
        for (String action : new String[] {"get_tree", "status"}) {
            setupAgain();
            assertEquals("320x470@0", call(action, new JSONObject(), null).getString("layout"));
            turn();
            long at = SystemClock.uptimeMillis();
            Thread late = new Thread(() -> {
                try {
                    Thread.sleep(250);
                } catch (InterruptedException ignored) {
                }
                shadowOf(app).setBoundsInScreen(new Rect(0, 0, 300, 400));
            });
            late.start();
            JSONObject ans = call(action, new JSONObject(), null);
            assertTrue(SystemClock.uptimeMillis() - at >= ScreenLayout.TURN_MS);
            assertEquals("320x470@90", ans.getString("layout"));
            JSONObject res = ans.getJSONObject("result");
            JSONArray windows = (res.has("screen") ? res.getJSONObject("screen") : res).getJSONArray("windows");
            assertEquals("[0,0,300,400]", windows.getJSONObject(0).getJSONArray("bounds").toString());
            at = SystemClock.uptimeMillis();
            call(action, json("{'settle':'none'}".replace("'settle':'none'", "get_tree".equals(action) ? "'settle':'none'" : "")), null);
            assertTrue("only once", SystemClock.uptimeMillis() - at < ScreenLayout.TURN_MS);
        }
    }

    private void setupAgain() throws Exception {
        stop();
        setup();
        shadowOf(ShadowDisplay.getDefaultDisplay()).setRotation(0);
    }

    @Test public void theFirstLookFindsNoTurn() {
        ScreenLayout l = new ScreenLayout();
        assertEquals(0, l.turning("a", 5000));
        assertEquals(1000, l.turning("b", 6000));
        assertEquals(400, l.turning("b", 6600));
        assertEquals("turned back", 1000, l.turning("a", 6700));
        assertEquals(0, l.turning("a", 7700));
    }

    private void openKeyboard() {
        a.clear();
        a.window(AccessibilityWindowInfo.TYPE_INPUT_METHOD, "Keyboard", new Rect(0, 300, 320, 470),
                Node.of("example.keyboard", "Keyboard", 0, 300, 320, 470));
        app = a.app("Canvas", Node.of("example.canvas", "FrameLayout", 0, 0, 320, 470)
                .add(Node.of("example.canvas", "Button", 40, 100, 140, 160).text("Go").click()));
    }

    /** The keyboard opened after the client's last look: what it saw at the point is under a key now. */
    @Test public void aTapOnAKeyNeedsAnAnswerThatShowedTheKeyboard() throws Exception {
        String bare = layout(), withKeys = bare + "+keyboard";
        assertEquals(bare, call("get_tree", new JSONObject(), null).getString("layout"));
        openKeyboard();
        JSONObject tap = json("{'x':160,'y':400,'settle':'none'}");
        JSONObject ans = call("click", tap, bare), res = ans.getJSONObject("result");
        assertEquals(res.toString(), "obscured", res.optString("error_code"));
        assertEquals("not_sent", res.getString("outcome"));
        assertEquals("ime", res.getJSONObject("covered_by").getString("type"));
        assertTrue(res.getJSONObject("screen").getBoolean("ime_visible"));
        assertEquals("the screen of the refusal shows it", withKeys, ans.getString("layout"));
        assertEquals(0, gestures().size());

        for (String seen : new String[] {withKeys, null}) {
            assertEquals("" + seen, "sent", call("click", tap, seen).getJSONObject("result").getString("outcome"));
        }
        assertEquals("beside the keyboard", "sent",
                call("click", json("{'x':90,'y':130,'settle':'none'}"), bare).getJSONObject("result").getString("outcome"));
        assertEquals("stale_screenshot", call("click", tap, BEFORE + "+keyboard").getJSONObject("result").optString("error_code"));
        assertEquals("a place that was found can lie under a key", bare, call("find", json("{'text':'Go'}"), null).getString("layout"));
        assertEquals(withKeys, call("status", new JSONObject(), null).getString("layout"));
    }

    @Test public void aPictureWithoutTheKeyboardHasNoKeysToTap() throws Exception {
        for (boolean open : new boolean[] {false, true}) {
            openKeyboard();
            JSONObject caller = new JSONObject().put(RpcDispatcher.PARAM_CALLER_ID, "a");
            int window = ReflectionHelpers.<Integer>callInstanceMethod(app, "getId");
            Screenshot shot = Screenshot.create(new Screenshot.ScreenContext(320, 470, 0, "example.canvas", window, new Rect(0, 0, 320, 470)), caller, null);
            shot.keyboard = open;
            ReflectionHelpers.callInstanceMethod(a.service, "recordScreenshot",
                    ClassParameter.from(JSONObject.class, caller), ClassParameter.from(Screenshot.class, shot));
            JSONObject res = call("click", json("{'x':160,'y':400,'settle':'none','coord_space':'screenshot','screenshot_id':'" + shot.id + "'}"), null)
                    .getJSONObject("result");
            assertEquals(res.toString(), open ? "sent" : "not_sent", res.getString("outcome"));
            assertEquals(res.toString(), open ? "" : "obscured", res.optString("error_code"));
        }
    }

    /** It has reported that it opens and is not listed yet: the tap would go out right before it comes. */
    @Test public void aTapWaitsForAKeyboardThatIsOpening() throws Exception {
        AccessibilityEvent opens = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED);
        opens.setClassName("android.inputmethodservice.SoftInputWindow");
        a.service.onAccessibilityEvent(opens);
        Thread late = new Thread(() -> {
            try {
                Thread.sleep(500);
            } catch (InterruptedException ignored) {
            }
            openKeyboard();
        });
        late.start();
        JSONObject res = call("click", json("{'x':160,'y':400,'settle':'none'}"), layout()).getJSONObject("result");
        assertEquals(res.toString(), "obscured", res.optString("error_code"));
        assertEquals(0, gestures().size());
    }

    /** The keyboard has not even reported that it opens when the next tap comes right behind a click that did not wait. */
    @Test public void aTapRightBehindAClickIntoAFieldWaitsForItsKeyboard() throws Exception {
        for (boolean opens : new boolean[] {true, false}) {
            setupAgain();
            Node field = Node.of("example.canvas", "android.widget.EditText", 40, 200, 240, 240).edit().click().hint("Name");
            shadowOf(field.info).setOnPerformActionListener((action, args) -> true);
            a.clear().app("Canvas", Node.of("example.canvas", "FrameLayout", 0, 0, 320, 470).add(field));
            EditorInfo info = new EditorInfo();
            info.inputType = InputType.TYPE_CLASS_TEXT;
            ReflectionHelpers.setField(a.service, "currentEditor", new ImeEditor(info, null));
            assertEquals("sent", call("click", json("{'hint':'Name','settle':'none','return_tree':false}"), null).getJSONObject("result").getString("outcome"));
            Thread late = new Thread(() -> {
                try {
                    Thread.sleep(500);
                } catch (InterruptedException ignored) {
                }
                if (opens) openKeyboard();
            });
            late.start();
            for (String expected : opens ? new String[] {"obscured"} : new String[] {"", ""}) {
                JSONObject res = call("click", json("{'x':160,'y':400,'settle':'none'}"), layout()).getJSONObject("result");
                assertEquals(res.toString(), expected, res.optString("error_code"));
            }
        }
    }

    // ---- the same size and rotation, and another app lies there

    private int notes, page;

    /** Two apps one above the other, each window with the id it has. */
    private void split(boolean swapped) {
        a.clear();
        for (boolean first : new boolean[] {true, false}) {
            String pkg = first == swapped ? "example.page" : "example.notes";
            Rect b = first ? new Rect(0, 0, 320, 230) : new Rect(0, 240, 320, 470);
            AccessibilityWindowInfo w = a.window(AccessibilityWindowInfo.TYPE_APPLICATION, pkg, b, Node.of(pkg, "FrameLayout", b.left, b.top, b.right, b.bottom)
                    .add(Node.of(pkg, "Button", 40, b.top + 20, 140, b.top + 80).text(pkg).click()));
            shadowOf(w).setId(first == swapped ? page : notes);
        }
    }

    private void setupSplit() {
        notes = 101;
        page = 102;
        split(false);
    }

    /** A call by client with the windows it was told of last; "outcome" also stands for a read that was not refused. */
    private JSONObject by(String client, String action, String params, String apps) throws Exception {
        return post(new JSONObject().put("action", action).put("params", json(params)).put("caller_id", client)
                .put("coords_layout", layout()).put("coords_apps", apps));
    }

    private static String refused(JSONObject answer) throws Exception {
        JSONObject res = answer.getJSONObject("result");
        return "stale_screenshot".equals(res.optString("error_code")) ? res.getString("error") : res.optString("error_code");
    }

    @Test public void coordinatesTouchNothingWhereAnotherAppLiesNow() throws Exception {
        setupSplit();
        String before = call("get_tree", new JSONObject(), null).getString("apps");
        assertEquals("101,example.notes,0,0,320,230;102,example.page,0,240,320,470", before);
        String[][] calls = {
                {"click", "{'x':90,'y':50}"},
                {"click", "{'x':90,'y':50,'window':'top','long_click':true}"},
                {"click", "{'x':90,'y':50,'window':'top','coord_space':'window'}"},
                {"scroll", "{'x1':90,'y1':150,'x2':90,'y2':50}"},
                {"drag", "{'x1':90,'y1':150,'x2':90,'y2':50}"},
                {"pinch", "{'scale':2,'center_x':160,'center_y':115}"},
                {"ocr", "{'region':{'x':1,'y':2,'width':30,'height':40}}"},
                {"get_pixels", "{'points':[{'x':1,'y':2}]}"},
                {"get_pixels", "{'region':{'x':1,'y':2,'width':30,'height':40}}"},
                {"screenshot", "{'crop':{'x':1,'y':2,'width':30,'height':40}}"},
                {"screenshot", "{'center_x':10,'center_y':20,'zoom':2}"}};
        split(true);
        for (String[] c : calls) {
            JSONObject ans = by("a", c[0], c[1], before), res = ans.getJSONObject("result");
            assertEquals(c[1] + res, "Another app is at this place now, unlike in the last screen you were given.", refused(ans));
            boolean input = !c[0].equals("ocr") && !c[0].equals("get_pixels") && !c[0].equals("screenshot");
            assertEquals(c[1], input ? "not_sent" : "", res.optString("outcome"));
            assertTrue(res.getJSONObject("screen").getString("tree").contains("example.page"));
            assertEquals("the screen of the refusal counts", "102,example.page,0,0,320,230;101,example.notes,0,240,320,470", ans.getString("apps"));
            assertEquals(0, gestures().size());
            // Without the screen it tells nothing new, and the next try is refused as well.
            ans = by("a", c[0], json(c[1]).put("return_tree", false).toString(), before);
            if (input) assertFalse(c[1] + ans, ans.has("apps"));
        }
        split(false);
        for (String[] c : calls) assertEquals(c[1], "", refused(by("a", c[0], c[1], before)).replace("screenshot_failed", ""));
    }

    @Test public void aWindowThatMovedIsRefusedUnlessItsOwnPixelsAreMeant() throws Exception {
        setupSplit();
        String before = call("status", new JSONObject(), null).getString("apps");
        split(true);
        for (String window : new String[] {"'example.notes'", "{'id':101}"}) {
            JSONObject res = by("a", "click", "{'x':90,'y':50,'coord_space':'window','window':" + window + "}", before).getJSONObject("result");
            assertEquals("the same place in the app that was named: " + res, "sent", res.optString("outcome"));
            assertEquals(290, res.getInt("y"));
        }
        shadowOf(a.service.getWindows().get(1)).setBoundsInScreen(new Rect(0, 140, 320, 470));
        String moved = "This window has moved, unlike in the last screen you were given.";
        split(false);
        shadowOf(a.service.getWindows().get(0)).setBoundsInScreen(new Rect(0, 0, 320, 330));
        shadowOf(a.service.getWindows().get(1)).setBoundsInScreen(new Rect(0, 340, 320, 470));
        assertEquals(moved, refused(by("a", "click", "{'x':90,'y':50}", before)));
        assertEquals(moved, refused(by("a", "click", "{'x':90,'y':50,'coord_space':'window','window':'example.notes'}", before)));
        assertEquals("the divider moved over the point", "Another app is at this place now, unlike in the last screen you were given.",
                refused(by("a", "click", "{'x':90,'y':300}", before)));
    }

    @Test public void anotherRefusalWithoutAScreenIsNoLookAtTheApps() throws Exception {
        setupSplit();
        String before = call("get_tree", new JSONObject(), null).getString("apps");
        a.clear().app("Other", Node.of("example.other", "FrameLayout", 0, 0, 320, 470));
        JSONObject ans = by("a", "click", "{'x':90,'y':50,'window':'top','return_tree':false}", before);
        assertEquals("window_not_found", refused(ans));
        assertTrue(ans.getJSONObject("result").has("windows"));
        assertFalse(ans.toString(), ans.has("apps"));
    }

    @Test public void theNextPageOfTheSameAppIsTheSameApp() throws Exception {
        String before = call("get_tree", new JSONObject(), null).getString("apps");
        a.clear().app("Next", Node.of("example.canvas", "FrameLayout", 0, 0, 320, 470));
        assertEquals("", refused(by("a", "click", "{'x':90,'y':130}", before)));
    }

    @Test public void whereNoAppLiesTheRuleSaysNothing() throws Exception {
        setupSplit();
        String before = call("get_tree", new JSONObject(), null).getString("apps");
        split(true);
        // The divider between them, and a panel over them.
        assertEquals("", refused(by("a", "get_pixels", "{'points':[{'x':90,'y':235}]}", before)).replace("screenshot_failed", ""));
        a.clear().window(AccessibilityWindowInfo.TYPE_SYSTEM, "Shade", new Rect(0, 0, 320, 470), Node.of("com.android.systemui", "FrameLayout", 0, 0, 320, 470));
        a.app("Other", Node.of("example.other", "FrameLayout", 0, 0, 320, 470));
        assertNotEquals("stale_screenshot", by("a", "click", "{'x':90,'y':50}", before).getJSONObject("result").optString("error_code"));
    }

    private void windowChanged(int id) {
        AccessibilityEvent ev = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOWS_CHANGED);
        ReflectionHelpers.setField(AccessibilityEvent.class, ev, "mWindowChangeTypes", AccessibilityEvent.WINDOWS_CHANGE_ADDED);
        ReflectionHelpers.setField(android.view.accessibility.AccessibilityRecord.class, ev, "mSourceWindowId", id);
        a.service.onAccessibilityEvent(ev);
    }

    /** The answer to an input that does not settle is there long before the app that it opens. */
    @Test public void whatTheClientsOwnInputOpensLaterIsKnown() throws Exception {
        String quick = "{'x':90,'y':130,'return_tree':false}", later = "{'x':90,'y':230,'return_tree':false,'settle':'none'}";
        for (int round = 0; round < 4; round++) {
            setupAgain();
            boolean sentByOther = round == 1, tooLate = round == 2, tree = round == 3;
            JSONObject ans = by("a", "click", tree ? "{'x':90,'y':130}" : quick, "");
            String apps = ans.getString("apps");
            assertEquals("a client that was shown the screen goes by that", !tree, apps.equals("~"));
            if (!tree) apps += ReflectionHelpers.<String>callInstanceMethod(a.service, "appsNow"); // what tsfunnel makes of it
            if (sentByOther) by("b", "click", quick, "");
            if (tooLate) ShadowSystemClock.advanceBy(Duration.ofMillis(AppWindows.OPENS_MS + 200));
            a.clear();
            AccessibilityWindowInfo opened = a.app("Opened", Node.of("example.opened", "FrameLayout", 0, 0, 320, 470));
            windowChanged(opened.getId());
            // It may think for long before it goes on.
            ShadowSystemClock.advanceBy(Duration.ofSeconds(20));
            assertEquals("round " + round, sentByOther || tooLate || tree, !refused(by("a", "click", later, apps)).isEmpty());
        }
    }

    /** A tap that went through beside the change, or by name, is no look at what changed before it. */
    @Test public void onlyAnInputThatChangesTheWindowsListsThem() throws Exception {
        setupSplit();
        String quick = "{'x':90,'y':50,'return_tree':false,'settle':'none'}";
        assertEquals("~", by("a", "click", quick, "").getString("apps"));
        Node button = Node.of("example.notes", "Button", 40, 20, 140, 80).text("Open").click();
        shadowOf(button.info).setOnPerformActionListener((action, args) -> {
            split(true);
            return true;
        });
        a.clear().app("Notes", Node.of("example.notes", "FrameLayout", 0, 0, 320, 470).add(button));
        String swapped = "~102,example.page,0,0,320,230;101,example.notes,0,240,320,470";
        assertEquals(swapped, by("a", "click", "{'text':'Open','return_tree':false,'settle':'none'}", "").getString("apps"));
        // This one says itself what is to be in front.
        assertEquals(swapped, by("a", "global_action", "{'action':'home','return_tree':false,'settle':'none'}", "").getString("apps"));
    }

    /** A wake shows nothing and opens nothing: its client goes by what it saw before, also when that is old. */
    @Test public void aWakeIsNoLookAtTheWindows() throws Exception {
        ShadowPowerManager power = shadowOf(TestApp.app().getSystemService(PowerManager.class));
        for (int round = 0; round < 4; round++) {
            setupAgain();
            setupSplit();
            boolean dark = (round & 1) > 0, script = round > 1;
            power.setIsInteractive(true);
            String before = call("get_tree", new JSONObject(), null).getString("apps");
            split(true);
            power.setIsInteractive(!dark);
            if (dark) new Thread(() -> {
                try {
                    Thread.sleep(500);
                } catch (InterruptedException ignored) {
                }
                power.setIsInteractive(true);
            }).start();
            JSONObject req = new JSONObject().put("action", "global_action").put("params", json("{'action':'wake'}")).put("caller_id", "a");
            if (script) req.put("script_epoch", InputPauseGuard.capture(a.service).epoch);
            JSONObject woken = post(req);
            assertEquals(woken.toString(), "sent", woken.getJSONObject("result").getString("outcome"));
            assertEquals(woken.toString(), dark, !woken.getJSONObject("result").has("already_on"));
            assertFalse(woken.toString(), woken.has("apps") || woken.has("layout"));
            String said = refused(by("a", "click", "{'x':90,'y':50}", before));
            assertTrue("round " + round + ": " + said, said.startsWith(AppWindows.OTHER_APP));
            assertEquals(0, gestures().size());
        }
        // Back changed no window here either.
        assertEquals("~", by("a", "global_action", "{'action':'back','return_tree':false,'settle':'none'}", "").getString("apps"));
    }

    @Test public void aProtectedAppInFrontIsAnsweredByTheGuard() throws Exception {
        String before = call("get_tree", new JSONObject(), null).getString("apps");
        Prefs.saveSensitiveApps(a.service, SensitiveApps.of("com.bank"));
        a.clear().app("Bank", Node.of("com.bank", "FrameLayout", 0, 0, 320, 470));
        JSONObject ans = by("a", "click", "{'x':90,'y':130}", before);
        assertEquals("blocked_app", refused(ans));
        assertFalse(ans.has("apps"));
        assertEquals(0, gestures().size());
        for (String[] c : new String[][] {{"ocr", "{'region':{'x':1,'y':2,'width':30,'height':40}}"}, {"get_pixels", "{'points':[{'x':1,'y':2}]}"},
                {"screenshot", "{'crop':{'x':1,'y':2,'width':30,'height':40}}"}, {"scroll", "{'x1':90,'y1':150,'x2':90,'y2':50}"}}) {
            assertEquals(c[0], "blocked_app", refused(by("a", c[0], c[1], before)));
        }
        String result = call("status", new JSONObject(), null).getJSONObject("result").toString();
        assertFalse(result, result.contains("\"apps\""));
    }

    @Test public void theTreeOfAScriptsInputIsNoLook() throws Exception {
        JSONObject req = new JSONObject().put("action", "click").put("params", json("{'x':90,'y':130}")).put("caller_id", "a")
                .put("script_epoch", InputPauseGuard.capture(a.service).epoch);
        for (boolean tree : new boolean[] {true, false}) {
            req.getJSONObject("params").put("return_tree", tree);
            JSONObject ans = post(req);
            assertEquals(ans.toString(), tree, ans.getJSONObject("result").has("screen"));
            assertTrue("it lists them also when nothing changed", ans.getString("apps").startsWith("~") && ans.getString("apps").length() > 1);
        }
    }
}
