package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.graphics.Rect;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.View;
import android.view.WindowInsets;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityWindowInfo;
import java.time.Duration;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowPowerManager;
import org.robolectric.util.ReflectionHelpers;

/** How long the control indicator stays up when several agents use the phone, and when it draws a picture. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class IndicatorTest {
    private static final long INPUT = 30_000;
    private static final long READ = 10_000;

    public static class TestService extends PhoneAccessibilityService {
        Runnable duringInput = () -> {};
        Runnable duringRead = () -> {};

        @Override
        public JSONObject performGlobal(JSONObject params) throws Exception {
            duringInput.run();
            return new JSONObject().put("outcome", BridgeException.SENT);
        }

        @Override
        public JSONObject getTree(JSONObject params) {
            Runnable r = duringRead;
            duringRead = () -> {};
            r.run();
            return new JSONObject();
        }
    }

    private TestService service;
    private AgentOverlay overlay;
    private RpcDispatcher rpc;

    @Before
    public void connect() {
        TestApp.reset();
        service = Robolectric.buildService(TestService.class).create().get();
        PhoneAccessibilityService.instance = service;
        BridgeState.update(e -> e.serviceRunning = true);
        shadowOf(service.getSystemService(PowerManager.class)).setIsInteractive(true);
        Prefs.setShowOverlay(service, true);
        overlay = new AgentOverlay(service);
        ReflectionHelpers.setField(PhoneAccessibilityService.class, service, "overlay", overlay);
        rpc = new RpcDispatcher(service);
    }

    @After
    public void disconnect() {
        service.onDestroy();
    }

    private void call(String action, String caller, long leaseMs) {
        try {
            rpc.dispatch(action, new JSONObject().put(RpcDispatcher.PARAM_CALLER_ID, caller),
                    SystemClock.uptimeMillis() + 45_000, caller, leaseMs);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private void pass(long ms) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms));
    }

    private void shown(String when) {
        assertTrue(when, ReflectionHelpers.<Boolean>getField(overlay, "visible"));
    }

    private void gone(String when) {
        assertFalse(when, ReflectionHelpers.<Boolean>getField(overlay, "visible"));
    }

    @Test
    public void aReadOfAnotherClientDoesNotEndTheIndicatorOfARunningCall() {
        service.duringInput = () -> {
            pass(1000);
            call("get_tree", "a", READ);
            pass(15_000);
            shown("b's call still runs");
        };
        call("global_action", "b", INPUT);
        pass(29_000);
        shown("b's lease");
        pass(2000);
        gone("after b's lease");
    }

    @Test
    public void aShorterLeaseDoesNotCutALongerOneShort() {
        call("global_action", "b", INPUT);
        pass(1000);
        call("get_tree", "a", READ);
        pass(15_000);
        shown("b's lease goes on");
        pass(15_000);
        gone("both leases are over");
    }

    @Test
    public void aCallFromBeforeTheIndicatorWasTakenDownDoesNotEndALaterOne() {
        int before = overlay.onActionStart("b", "read_list");
        pass(100);
        service.hideOverlay();
        pass(100);
        gone("taken down");
        int later = overlay.onActionStart("a", "read_list");
        overlay.onActionEnd(before, "b", 1000);
        pass(15_000);
        shown("a's call runs");
        overlay.onActionEnd(later, "a", 1000);
        pass(2000);
        gone("a's lease is over");
    }

    /** The owner opens a protected app between two calls: no agent sees or touches it, so none is shown to be at work. */
    @Test
    public void aProtectedAppTakesTheIndicatorDownByItself() {
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, "com.example.bank").commit();
        A11y windows = new A11y();
        AccessibilityWindowInfo chat = windows.app("Chat", Node.of("com.example.chat", "FrameLayout", 0, 0, 320, 470));
        AccessibilityWindowInfo bank = windows.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Bank", new Rect(0, 235, 320, 470),
                Node.of("com.example.bank", "FrameLayout", 0, 235, 320, 470));
        for (boolean hold : new boolean[] {true, false}) {
            Prefs.setKeepScreenOn(service, hold);
            for (int type : new int[] {AccessibilityEvent.TYPE_WINDOWS_CHANGED, AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED}) {
                shadowOf(service).setWindows(java.util.Collections.singletonList(chat));
                call(hold ? "global_action" : "get_tree", "a", INPUT);
                pass(1000);
                AccessibilityEvent event = AccessibilityEvent.obtain(type);
                event.setPackageName("com.example.chat");
                service.onAccessibilityEvent(event);
                pass(100);
                shown("an ordinary app");
                shadowOf(service).setWindows(java.util.Arrays.asList(chat, bank));
                service.onAccessibilityEvent(event);
                pass(1);
                gone("a protected app");
                shadowOf(service).setWindows(java.util.Collections.singletonList(chat));
                service.onAccessibilityEvent(event);
                pass(1000);
                gone("only the next call brings it back");
            }
        }
        Prefs.setSensitiveGuard(service, false);
        call("get_tree", "a", INPUT);
        pass(1000);
        shadowOf(service).setWindows(java.util.Arrays.asList(chat, bank));
        service.onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOWS_CHANGED));
        pass(100);
        shown("the guard is off");
    }

    @Test
    public void aReleaseTakesTheIndicatorDownAtOnce() {
        call("global_action", "a", INPUT);
        pass(1000);
        shown("a's lease");
        call("release", "a", 0);
        pass(1000);
        gone("released");
    }

    @Test
    public void aReleaseLeavesTheIndicatorToAReadThatStillRuns() {
        service.duringRead = () -> {
            pass(1000);
            call("global_action", "a", INPUT);
            call("release", "a", 0);
            pass(5000);
            shown("b still reads");
        };
        call("get_tree", "b", READ);
        pass(9000);
        shown("b's lease");
        pass(2000);
        gone("after b's lease");
    }

    @Test
    public void aReleaseEndsTheLeaseOfThatClientAlone() {
        service.duringInput = () -> {
            pass(1000);
            call("get_tree", "a", INPUT);
            call("release", "a", 0);
        };
        call("global_action", "b", READ);
        pass(9000);
        shown("b's lease");
        pass(2000);
        gone("a gave its longer one up while b's input ran");

        service.duringInput = () -> {};
        call("global_action", "b", INPUT);
        call("get_tree", "a", READ);
        call("release", "b", 0);
        pass(9000);
        shown("a's lease");
        call("release", "a", 0);
        pass(1000);
        gone("both have released");
    }

    /** The lease's clock stops with a phone that sleeps: hours later the indicator would be over the lock screen. */
    @Test
    public void nothingIsLeftOfItWhenTheScreenGoesOff() {
        BridgeService bridge = TestApp.service();
        ReflectionHelpers.callInstanceMethod(bridge, "registerPowerReceivers");
        try {
            call("global_action", "a", INPUT);
            pass(5000);
            shown("a's lease");
            shadowOf(service.getSystemService(PowerManager.class)).setIsInteractive(false);
            bridge.sendBroadcast(new Intent(Intent.ACTION_SCREEN_OFF));
            pass(0);
            gone("the screen is off");

            shadowOf(service.getSystemService(PowerManager.class)).setIsInteractive(true);
            pass(1000);
            gone("nor is it there when the screen comes on");
            call("global_action", "a", INPUT);
            pass(0);
            shown("the next call shows it again");
        } finally {
            bridge.unregisterReceiver(ReflectionHelpers.getField(bridge, "powerReceiver"));
        }
    }

    /** The screen went off before the call, so no broadcast comes that would take the indicator down. */
    @Test
    public void aCallInTheDarkLeavesNothingOfIt() {
        ShadowPowerManager power = shadowOf(service.getSystemService(PowerManager.class));
        for (String action : new String[] {"get_tree", "click", "wait", "screenshot"}) {
            power.setIsInteractive(false);
            call(action, "a", INPUT);
            pass(300);
            power.setIsInteractive(true);
            pass(0);
            gone(action + " in the dark");
        }
        power.setIsInteractive(false);
        service.duringInput = () -> {
            power.setIsInteractive(true);
            pass(100);
            shown("the call has lit the screen");
        };
        call("global_action", "a", INPUT);
        pass(5000);
        shown("its lease");
    }

    @Test
    public void aCallWhoseEndNeverComesDoesNotKeepTheIndicatorUp() {
        overlay.onActionStart("a", "click");
        pass(50_000);
        shown("a long call");
        pass(11_000);
        gone("no call takes that long");
    }

    @Test
    public void switchedOffDuringACallItStaysOff() {
        service.duringInput = () -> {
            pass(100);
            Prefs.setShowOverlay(service, false);
            pass(100);
            gone("switched off");
        };
        call("global_action", "a", INPUT);
        pass(1000);
        gone("the end of the call does not bring it back");
    }

    // ---------------------------------------------------------------- pictures

    /** What is on the screen: the last picture that was asked for. */
    private Bitmap shown;
    private int vsyncMs = 16;

    private View view() {
        return ReflectionHelpers.getField(overlay, "view");
    }

    private float state(String field) {
        return ReflectionHelpers.<Float>getField(view(), field);
    }

    /** Lets time pass as the display does, and returns how many pictures were drawn: only when one was asked for. */
    private int pictures(long ms) {
        return pictures(ms, () -> {});
    }

    private int pictures(long ms, Runnable afterEach) {
        int drawn = 0;
        // Else Robolectric turns the clock on by itself with every frame.
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(vsyncMs));
        for (long t = 0; t < ms; t += vsyncMs) {
            pass(vsyncMs);
            View v = view();
            boolean asked = shadowOf(v).wasInvalidated();
            shadowOf(v).clearWasInvalidated();
            // Android draws nothing for a hidden view, and forgets that it was asked.
            if (!asked || !v.isAttachedToWindow() || v.getVisibility() != View.VISIBLE) continue;
            shown = draw();
            drawn++;
            afterEach.run();
        }
        return drawn;
    }

    private Bitmap draw() {
        Bitmap b = Bitmap.createBitmap(view().getWidth(), view().getHeight(), Bitmap.Config.ARGB_8888);
        view().draw(new Canvas(b));
        return b;
    }

    /** Nothing is drawn any more, and what is on the screen is what would be drawn now. */
    private void rests(String when) {
        assertEquals(when + ": pictures at rest", 0, pictures(5000));
        assertTrue(when + ": the picture is out of date", draw().sameAs(shown));
        assertEquals(when + ": bright", 0f, state("energy"), 0f);
        shown(when);
    }

    private void aCall(String client, long leaseMs) {
        int id = overlay.onActionStart(client, "click", client);
        pictures(100);
        overlay.onActionEnd(id, client, leaseMs);
        pictures(4000);
    }

    @Test
    public void theLightTravelsWhileACallRunsAndRestsOneLapAfterIt() {
        int id = overlay.onActionStart("a", "click", "a");
        int running = pictures(10_000);
        assertTrue("while the call runs: " + running, running > 600);
        overlay.onActionEnd(id, "a", 120_000);
        int after = pictures(3100);
        assertTrue("the lap after it: " + after, after > 185);
        assertTrue("then it stops", pictures(500) < 12);
        rests("the lease is held");
        float place = state("lap");
        assertEquals(0, pictures(60_000));

        id = overlay.onActionStart("a", "click", "a");
        assertTrue("the next call moves it again", pictures(1000) > 55);
        assertTrue("from where it was: " + place + " " + state("lap"), Math.abs((state("lap") - place + 1f) % 1f - 0.23f) < 0.05f);
        overlay.onActionEnd(id, "a", 120_000);
        pictures(3600);
        rests("after the next call");
    }

    @Test
    public void theLightStartsAndStopsSoftly() {
        aCall("a", 120_000);
        float[] last = {state("lap")};
        java.util.List<Float> steps = new java.util.ArrayList<>();
        Runnable step = () -> {
            steps.add((state("lap") - last[0] + 1f) % 1f);
            last[0] = state("lap");
        };
        int id = overlay.onActionStart("a", "click", "a");
        pictures(1000, step);
        float full = 16f / 3200f;
        assertTrue("the first step: " + steps, steps.get(0) < 0.1f * full);
        for (int i = 1; i < steps.size(); i++) assertTrue("faster and faster: " + steps, steps.get(i) > steps.get(i - 1) - 1e-5f);
        assertEquals("full speed: " + steps, full, steps.get(steps.size() - 1), 1e-4f);
        overlay.onActionEnd(id, "a", 120_000);
        pictures(2100, step);
        assertEquals("full speed until the last second", full, steps.get(steps.size() - 1), 1e-4f);
        steps.clear();
        pictures(1050, step);
        for (int i = 1; i < steps.size(); i++) assertTrue("slower and slower: " + steps, steps.get(i) < steps.get(i - 1) + 1e-5f);
        assertTrue("the last step: " + steps, steps.get(steps.size() - 1) < 0.05f * full);
    }

    @Test
    public void quickCallsKeepTheLightAtFullSpeed() {
        aCall("a", 120_000);
        int drawn = 0;
        for (int i = 0; i < 10; i++) {
            int id = overlay.onActionStart("a", "click", "a");
            drawn += pictures(200);
            overlay.onActionEnd(id, "a", 120_000);
            drawn += pictures(1800);
            assertEquals("after call " + i, 1f, state("pace"), 0f);
        }
        assertTrue("" + drawn, drawn > 1200);
        pictures(2000);
        rests("after the last one");
    }

    /** At 120 Hz the light takes every second frame, also when something else asked for one in between. */
    @Test
    public void aFastDisplayDoesNotDoubleThePictures() {
        int id = overlay.onActionStart("a", "click", "a");
        pictures(100);
        shadowOf(view().getDisplay()).setRefreshRate(120f);
        view().dispatchApplyWindowInsets(new WindowInsets.Builder().build());
        view().invalidate();
        vsyncMs = 8;
        pictures(1000);
        for (int i = 0; i < 5; i++) {
            pictures(8 * (i + 1));
            overlay.onActionEnd(overlay.onActionStart("b", "get_tree", "b"), "b", 120_000);
        }
        int drawn = pictures(4000);
        assertEquals(12L, (long) ReflectionHelpers.<Long>getField(view(), "idleFrameDelayMs"));
        assertTrue("4 s: " + drawn, drawn > 230 && drawn < 260);
        overlay.onActionEnd(id, "a", 120_000);
        pictures(4000);
        rests("on a fast display");
    }

    @Test
    public void theCursorDimsOnTimeWhileTheLightRests() {
        aCall("a", 120_000);
        rests("before");
        overlay.press(100, 100, 100);
        int press = pictures(900); // the press ends after 150 + 170 ms, what spreads from it 130 ms later
        assertTrue("the press: " + press, press > 25 && press < 32);
        assertEquals("nothing in between", 0, pictures(80));
        assertEquals(1f, state("curDim"), 0f);
        int dim = pictures(1100);
        assertTrue("one series: " + dim, dim > 20 && dim < 50);
        assertEquals(0.45f, state("curDim"), 0f);
        rests("the cursor is dim");
    }

    @Test
    public void theLabelLeavesTheKeyboardWhileTheLightRests() {
        aCall("a", 120_000);
        rests("before");
        android.graphics.RectF label = ReflectionHelpers.getField(view(), "labelBottomRect");
        float before = label.bottom;
        for (int keyboard : new int[] {200, 0}) {
            WindowInsets insets = new WindowInsets.Builder()
                    .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, keyboard)).build();
            ReflectionHelpers.setField(view().getRootView().getParent(), "mLastWindowInsets", insets);
            view().dispatchApplyWindowInsets(insets);
            assertEquals("one picture", 1, pictures(500));
            if (keyboard > 0) assertTrue("above it: " + label, label.bottom <= 470 - keyboard);
            else assertEquals("back again", before, label.bottom, 0f);
            rests("keyboard " + keyboard);
        }
    }

    /** An input near the label moves it, also when the light rests: an input can outlast its call. */
    @Test
    public void theLabelLeavesAnInputWhileTheLightRests() {
        aCall("a", 120_000);
        android.graphics.RectF label = ReflectionHelpers.getField(view(), "labelBottomRect");
        int y = (int) label.centerY();
        float low = state("labelShownTop");
        overlay.press((int) label.centerX(), y, 100);
        pictures(3000);
        assertTrue(state("labelShownTop") + " from " + low, state("labelShownTop") < y - 40);
        rests("lifted");
        overlay.nudge(40, 60, 0, 1);
        pictures(3000);
        assertEquals("back again", low, state("labelShownTop"), 0f);
        rests("low");
    }

    @Test
    public void aTurnOrAFoldIsDrawnWhileTheLightRests() {
        aCall("a", 120_000);
        for (int[] size : new int[][] {{470, 320}, {200, 470}, {320, 470}}) {
            view().layout(0, 0, size[0], size[1]);
            assertTrue(size[0] + "x" + size[1], pictures(500) > 0);
            assertEquals(size[0], shown.getWidth());
            rests(size[0] + "x" + size[1]);
        }
        view().dispatchConfigurationChanged(service.getResources().getConfiguration());
        assertEquals("half a turn, a theme, a language", 1, pictures(500));
        rests("after a change of the configuration");
    }

    /** A picture or a gesture hides the indicator. Whatever ended meanwhile must not be left as it was. */
    @Test
    public void hiddenForAMomentItComesBackAsItShouldBe() {
        for (boolean picture : new boolean[] {true, false}) {
            Runnable hide = picture ? () -> overlay.suppressForScreenshot(true) : overlay::beginInputPassthrough;
            Runnable show = picture ? () -> overlay.suppressForScreenshot(false) : overlay::endInputPassthrough;
            aCall("a", 120_000);
            hide.run();
            assertEquals(0, pictures(500));
            show.run();
            assertEquals("at rest: one picture", 1, pictures(500));
            rests("shown again");

            int id = overlay.onActionStart("a", "click", "a");
            overlay.press(100, 100, 50);
            pictures(500);
            assertEquals("bright", 1f, state("energy"), 0.05f);
            hide.run();
            overlay.onActionEnd(id, "a", 120_000);
            assertEquals(0, pictures(8000));
            show.run();
            pictures(4500);
            rests("the call ended while it was hidden");
            assertEquals(0.45f, state("curDim"), 0f);
        }
    }

    @Test
    public void aSecondClientComesAndGoesWhileTheLightRests() {
        aCall("a", 120_000);
        rests("a alone");
        aCall("b", 60_000);
        rests("b came");
        assertEquals("b", ReflectionHelpers.getField(view(), "shownOwner"));
        overlay.onRelease("b");
        assertEquals("a's name again, and nothing moves", 1, pictures(1000));
        assertEquals("a", ReflectionHelpers.getField(view(), "shownOwner"));
        rests("b went");
        overlay.onRelease("a");
        int fade = pictures(1000);
        assertTrue("the fade: " + fade, fade > 8 && fade < 25);
        gone("a went");

        // A lease that ends by itself takes the name along as well, but not the name of one that still holds the screen.
        aCall("a", 120_000);
        aCall("b", 10_000);
        assertEquals("b", ReflectionHelpers.getField(view(), "shownOwner"));
        pictures(10_000);
        assertEquals("a", ReflectionHelpers.getField(view(), "shownOwner"));
        rests("b's lease is over");
        aCall("b", 10_000);
        aCall("c", 60_000);
        pictures(10_000);
        assertEquals("c", ReflectionHelpers.getField(view(), "shownOwner"));
        pictures(60_000);
        assertEquals("a", ReflectionHelpers.getField(view(), "shownOwner"));
        overlay.onRelease("a");
        pictures(1000);
        gone("all of them are gone");

        // A revoked client whose call still runs: the light comes to rest as after any other.
        aCall("a", 120_000);
        overlay.onActionStart("b", "click", "b");
        assertTrue(pictures(1000) > 55);
        overlay.onRevoke("b");
        assertTrue(pictures(2000) > 120);
        pictures(2000);
        rests("b was revoked");
    }

    @Test
    public void theEndOfTheLeaseFadesOutOfRest() {
        aCall("a", 30_000);
        assertEquals(0, pictures(25_000));
        shown("the lease");
        int fade = pictures(2000);
        assertTrue("the fade: " + fade, fade > 8 && fade < 25);
        gone("after the lease");
        assertFalse(view().isAttachedToWindow());
        aCall("a", 30_000);
        rests("the next session");
    }
}
