package me.hyunseob.droidpod;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.accessibilityservice.AccessibilityService;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.PendingIntent;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Region;
import android.media.AudioManager;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import android.util.Base64;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.TextView;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowAccessibilityService.GestureDispatch;
import org.robolectric.util.ReflectionHelpers;

/** The owner's black screen. What only a phone shows (the layer on the display, the pixel a touch goes through) is in docs/development.md. */
@RunWith(RobolectricTestRunner.class)
public class BlackScreenTest {
    private static final int RED = 0xffcc0000, BLUE = 0xff0000cc, GREEN = 0xff00aa00;

    public static class Service extends PhoneAccessibilityService {
        /** The windows Android was asked to draw, and what it answers for them: a colour, or how it refuses. */
        final List<Integer> captured = new ArrayList<>();
        final Map<Integer, Integer> colors = new HashMap<>(), refusals = new HashMap<>();
        boolean dismissDuringCapture;
        int regionChecks;
        private int sinceOpened;
        /** So often the way of the last gesture is still reported after it was closed. */
        int stale;
        boolean neverReady;
        Runnable duringWait;
        /** So many answers never come. */
        int lost;
        /** The black screen of the other edition is up, which this service does not hold. */
        boolean otherCovers;
        private final List<Integer> drawn = new ArrayList<>();

        // Robolectric does not publish the ViewRoot touch region to accessibility.
        @Override boolean curtainIsOpen(int... starts) {
            if (ReflectionHelpers.getField(blackScreen, "pass") == null) {
                sinceOpened = 0;
                return stale-- > 0;
            }
            regionChecks++;
            if (regionChecks == 1 && duringWait != null) duringWait.run();
            return !neverReady && ++sinceOpened >= 2;
        }

        /** What Android reports, in place of the answer above. */
        boolean isReportedOpen(int... starts) {
            return super.curtainIsOpen(starts);
        }

        @Override public void takeScreenshot(int display, Executor executor, TakeScreenshotCallback cb) {
            assertTrue("Must never take a display screenshot under the curtain", blackScreen == null && !otherCovers);
            cb.onSuccess(null);
        }

        @Override public void takeScreenshotOfWindow(int window, Executor executor, TakeScreenshotCallback cb) {
            assertTrue(blackScreen != null || otherCovers);
            captured.add(window);
            if (lost-- > 0) return;
            if (dismissDuringCapture) dismissBlackScreen(blackScreen);
            if (refusals.containsKey(window)) {
                cb.onFailure(refusals.get(window));
                return;
            }
            drawn.add(window);
            cb.onSuccess(null);
        }

        @Override Bitmap softBitmap(ScreenshotResult result) {
            // They are read from the bottom up.
            int window = 0;
            Rect r = new Rect();
            for (AccessibilityWindowInfo w : getWindows()) {
                if (!drawn.contains(w.getId())) continue;
                window = w.getId();
                w.getBoundsInScreen(r);
            }
            drawn.remove((Integer) window);
            return plain(r.width(), r.height(), colors.getOrDefault(window, RED));
        }

        @Override Bitmap screenshotBitmap(ScreenshotResult result, Screenshot shot) {
            return plain(320, 470, GREEN);
        }

        private static Bitmap plain(int width, int height, int color) {
            Bitmap b = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            b.eraseColor(color);
            return b;
        }
    }

    private Service service;
    private A11y windows;

    @Before public void connect() {
        TestApp.reset();
        A11y.reset();
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, "com.private.app")
                .putBoolean(Prefs.KEY_SETUP_COMPLETED, true).commit();
        BridgeState.update(e -> e.serviceRunning = true);
        windows = new A11y();
        windows.app("App", Node.of("com.example.app", "View", 0, 0, 320, 470));
        service = Robolectric.buildService(Service.class).create().get();
        publish();
        service.onServiceConnected();
    }

    @After public void disconnect() {
        service.onDestroy();
        shadowOf(Looper.getMainLooper()).idle();
    }

    /** Shows the service what windows holds now. */
    private void publish() {
        shadowOf(service).setWindows(windows.service.getWindows());
        shadowOf(service).setRootInActiveWindow(windows.service.getRootInActiveWindow());
    }

    /** Two apps side by side, 160 px each, with a button in both; the left one is in front. */
    private AccessibilityWindowInfo[] split() {
        windows.clear();
        Node left = Node.of("com.example.l", "FrameLayout", 0, 0, 160, 470)
                .add(Node.of("com.example.l", "Button", 10, 20, 100, 80).text("Left").click());
        Node right = Node.of("com.example.r", "FrameLayout", 160, 0, 320, 470)
                .add(Node.of("com.example.r", "Button", 170, 100, 310, 160).text("Go").click());
        AccessibilityWindowInfo l = windows.window(AccessibilityWindowInfo.TYPE_APPLICATION, "L", new Rect(0, 0, 160, 470), left);
        shadowOf(l).setActive(true);
        shadowOf(l).setFocused(true);
        AccessibilityWindowInfo r = windows.window(AccessibilityWindowInfo.TYPE_APPLICATION, "R", new Rect(160, 0, 320, 470), right);
        shadowOf(windows.service).setRootInActiveWindow(left.info);
        service.colors.put(l.getId(), RED);
        service.colors.put(r.getId(), BLUE);
        publish();
        return new AccessibilityWindowInfo[] { l, r };
    }

    private BlackScreen start() {
        assertTrue(service.startBlackScreen());
        shadowOf(Looper.getMainLooper()).idle();
        return service.blackScreen;
    }

    private JSONObject call(String action, JSONObject params) throws Exception {
        return new RpcDispatcher(service).dispatch(action, params, SystemClock.uptimeMillis() + 5000, "Agent", 0);
    }

    // ------------------------------------------------------------ the owner starts and ends it

    @Test public void settingsOnlyAndNoAutomaticStart() {
        Screen screen = Screen.launch(new Transcript());
        assertFalse(screen.canTap("Start"));
        screen.tap("Settings");
        assertTrue(screen.canTap("Start"));
        assertNull(service.blackScreen);
        InputPauseGuard.setPaused(service, true);
        screen.tap("Start");
        assertNull(service.blackScreen);
        InputPauseGuard.setPaused(service, false);
        assertNull(service.blackScreen);
        screen.tap("Start");
        assertNotNull(service.blackScreen);
    }

    private void tap(BlackScreen screen, long t, int device) {
        for (int action : new int[]{ MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP }) {
            MotionEvent event = MotionEvent.obtain(t, t + action * 20, action, 100, 120, 1, 1, 0, 1, 1, device, 0);
            assertTrue(screen.onTouchEvent(event));
            event.recycle();
        }
    }

    @Test public void consumesTouchesAndOnlyLocalDoubleTapExitsWithoutPausing() {
        BlackScreen screen = start();
        WindowManager.LayoutParams lp = (WindowManager.LayoutParams) screen.getLayoutParams();
        assertEquals(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, lp.type);
        assertEquals(0, lp.flags & (WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON));
        long now = SystemClock.uptimeMillis();
        tap(screen, now, -1);
        tap(screen, now + 150, -1);
        assertSame(screen, service.blackScreen);
        tap(screen, now + 600, 3);
        assertSame(screen, service.blackScreen);
        tap(screen, now + 750, 3);
        assertNull(service.blackScreen);
        assertFalse(Prefs.isPaused(service));
        assertFalse(Prefs.hardwarePauseEnabled(service));
        pressTwice();
        assertFalse(Prefs.isPaused(service));
    }

    private void pressTwice() {
        press(1000);
        press(1200);
    }

    private void press(long t) {
        service.onKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_VOLUME_DOWN, 0));
        service.onKeyEvent(new KeyEvent(t, t + 30, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_VOLUME_DOWN, 0));
    }

    @Test public void globalShortcutSurvivesSessionChanges() throws Exception {
        try (FakeTsfunnel server = new FakeTsfunnel().status("{\"paused\":true,\"client_count\":0}")) {
            Prefs.setHardwarePause(service, true);
            press(1000);
            service.dismissBlackScreen(start());
            press(1200);
            assertTrue(Prefs.isPaused(service));
            TestApp.settle();
        }
    }

    @Test public void sessionOnlyShortcutCannotSpanTwoSessions() {
        BlackScreen screen = start();
        press(1000);
        service.dismissBlackScreen(screen);
        start();
        press(1200);
        assertFalse(Prefs.isPaused(service));
    }

    @Test public void hardwareShortcutPausesEvenWithGlobalShortcutOff() throws Exception {
        try (FakeTsfunnel server = new FakeTsfunnel().status("{\"paused\":true,\"client_count\":0}")) {
            start();
            pressTwice();
            shadowOf(Looper.getMainLooper()).idle();
            assertNull(service.blackScreen);
            assertTrue(Prefs.isPaused(service));
            assertFalse(Prefs.hardwarePauseEnabled(service));
            TestApp.settle();
        }
    }

    private String label(BlackScreen screen) {
        return ReflectionHelpers.<TextView>getField(screen, "status").getText().toString();
    }

    @Test public void shiftsAndTracksControlEvenWithIndicatorOff() {
        Prefs.setShowOverlay(service, false);
        BlackScreen screen = start();
        View label = screen.getChildAt(0);
        String idle = label(screen);
        float y = label.getTranslationY();
        int id = service.overlayActionStart("Example", "click", "a");
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals("Example is controlling", label(screen));
        service.overlayActionEnd(id, "a", 20_000);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31));
        assertEquals(idle, label(screen));
        assertNotEquals(y, label.getTranslationY(), 0.01f);
        assertSame(screen, service.blackScreen);
    }

    @Test public void theControlLightStaysDarkUntilTheScreenIsUncovered() {
        Prefs.setShowOverlay(service, true);
        AgentOverlay light = ReflectionHelpers.getField(service, "overlay");
        int id = service.overlayActionStart("Example", "click", "a");
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(ReflectionHelpers.<Boolean>getField(light, "attached"));
        BlackScreen screen = start();
        assertEquals("Example is controlling", label(screen));
        assertFalse(ReflectionHelpers.<Boolean>getField(light, "attached"));
        service.overlayActionEnd(id, "a", 20_000);
        id = service.overlayActionStart("Example", "swipe", "a");
        shadowOf(Looper.getMainLooper()).idle();
        assertFalse(ReflectionHelpers.<Boolean>getField(light, "attached"));
        service.closeBlackScreen(screen, true);
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue("the owner sees who is at work", ReflectionHelpers.<Boolean>getField(light, "attached"));
        service.overlayActionEnd(id, "a", 0);
    }

    // ------------------------------------------------------------ what else ends it

    private void assertEndedForGood(String why) {
        shadowOf(Looper.getMainLooper()).idle();
        assertNull(why, service.blackScreen);
        assertFalse("the agents go on", Prefs.isPaused(service));
        service.getSystemService(AudioManager.class).setMode(AudioManager.MODE_NORMAL);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(2));
        assertNull("it does not come back by itself", service.blackScreen);
    }

    /** Android refuses to take away a listener that it never got. */
    @Test public void aBlackScreenThatCouldNotStartIsTakenAwayWithoutAnError() {
        new BlackScreen(service).remove();
    }

    @Test public void aCallUncoversThePhone() {
        AudioManager audio = service.getSystemService(AudioManager.class);
        for (int mode : new int[] {AudioManager.MODE_RINGTONE, AudioManager.MODE_IN_CALL}) {
            start();
            audio.setMode(mode);
            assertEndedForGood("mode " + mode);
        }
        BlackScreen screen = start();
        audio.setMode(AudioManager.MODE_IN_COMMUNICATION); // a voice message is recorded like this, too
        shadowOf(Looper.getMainLooper()).idle();
        assertSame(screen, service.blackScreen);
    }

    private Notification notification(String category, boolean fillsScreen) {
        Notification.Builder n = new Notification.Builder(service, "c").setSmallIcon(1).setContentTitle("Ann").setCategory(category);
        if (fillsScreen) n.setFullScreenIntent(PendingIntent.getActivity(service, 0, new Intent("x"), PendingIntent.FLAG_IMMUTABLE), true);
        return n.build();
    }

    @Test public void anAlarmOrACallOfAnAppUncoversThePhone() {
        NotificationBridgeService listener = Robolectric.buildService(NotificationBridgeService.class).create().get();
        for (boolean access : new boolean[] {true, false}) {
            for (String category : new String[] {Notification.CATEGORY_ALARM, Notification.CATEGORY_CALL, null, Notification.CATEGORY_MESSAGE}) {
                for (boolean fillsScreen : new boolean[] {false, true}) {
                    BlackScreen screen = service.blackScreen == null ? start() : service.blackScreen;
                    Notification n = notification(category, fillsScreen);
                    if (access) {
                        listener.onNotificationPosted(new StatusBarNotification("com.example.clock", "com.example.clock", 1, null,
                                10101, 1, 0, n, Process.myUserHandle(), 1));
                    } else {
                        AccessibilityEvent event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED);
                        event.setPackageName("com.example.clock");
                        event.setParcelableData(n);
                        service.onAccessibilityEvent(event);
                    }
                    String what = category + ", fills the screen " + fillsScreen + ", access " + access;
                    if (fillsScreen && !Notification.CATEGORY_MESSAGE.equals(category)) assertEndedForGood(what);
                    else assertSame(what, screen, service.blackScreen);
                }
            }
        }
    }

    @Test public void refusedAppLaunchDoesNotUncoverTheCurrentApp() throws Exception {
        BlackScreen screen = start();
        JSONObject reply = call("open_app", new JSONObject().put("app", "com.private.app"));
        assertEquals("blocked_app", reply.optString("error_code"));
        shadowOf(Looper.getMainLooper()).idle();
        assertSame(screen, service.blackScreen);
    }

    @Test public void anAgentThatOpensDroidPodDoesNotUncoverThePhone() throws Exception {
        BlackScreen screen = start();
        windows.clear();
        windows.app("DroidPod", Node.of(BridgeService.PACKAGE, "View", 0, 0, 320, 470));
        publish();
        JSONObject reply = call("click", new JSONObject().put("x", 100).put("y", 100));
        assertEquals(reply.toString(), "protected_ui", reply.optString("error_code"));
        shadowOf(Looper.getMainLooper()).idle();
        assertSame(screen, service.blackScreen);
    }

    private void front(String pkg) {
        windows.clear().app("Front", Node.of(pkg, "View", 0, 0, 320, 470));
        publish();
    }

    /** All agents would be refused, and the owner cannot see that. But whatever an agent opens ends nothing. */
    @Test public void aPageOfDroidPodThatStaysInFrontEndsWhatTheOwnerStartedThere() {
        Arrays.fill(PhoneAccessibilityService.STAYS_MS, 20);
        front(BridgeService.PACKAGE);
        assertTrue(service.endIfOwnPageStays(start(), () -> true));
        shadowOf(Looper.getMainLooper()).idle();
        assertNull(service.blackScreen);
        assertFalse(Prefs.isPaused(service));

        BlackScreen screen = start();
        assertFalse("left or opened again since", service.endIfOwnPageStays(screen, () -> false));
        for (String other : new String[] {"com.example.home", "com.example.app"}) {
            front(BridgeService.PACKAGE);
            int[] looks = {0};
            assertFalse(other, service.endIfOwnPageStays(screen, () -> {
                if (++looks[0] == 2) front(other);
                return true;
            }));
            assertEquals(2, looks[0]);
            assertFalse(other + " alone", service.endIfOwnPageStays(screen, () -> true));
        }
        front(BridgeService.PACKAGE);
        BlackScreen[] next = {null};
        assertFalse("another one by now", service.endIfOwnPageStays(screen, () -> {
            if (next[0] == null) {
                service.dismissBlackScreen(screen);
                next[0] = start();
            }
            return true;
        }));
        shadowOf(Looper.getMainLooper()).idle();
        assertNotNull(next[0]);
        assertSame(next[0], service.blackScreen);
    }

    @Test public void startLooksWhetherItsPageIsGoneAndAnAgentThatOpensItChangesNothing() throws Exception {
        Arrays.fill(PhoneAccessibilityService.STAYS_MS, 200);
        for (boolean opened : new boolean[] {false, true}) {
            Screen page = Screen.launch(new Transcript());
            page.tap("Settings");
            front(BridgeService.PACKAGE);
            page.tap("Start");
            assertNotNull(service.blackScreen);
            if (opened) {
                page.activity.onResume();
                page.activity.onPause();
            }
            for (Thread t : Thread.getAllStackTraces().keySet()) if (t.getName().equals("black screen start")) t.join(10_000);
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(opened, service.blackScreen != null);
            assertEquals(opened ? null : service.getString(R.string.black_screen_stayed), org.robolectric.shadows.ShadowToast.getTextOfLatestToast());
        }
    }

    /**
     * An app hangs before it has said its name: it may be protected, so no light is drawn over it. But only one that is
     * known to be ends the black screen, whether an agent leaves the app or an input led to it.
     */
    @Test @Config(shadows = {SlowApps.Window.class, SlowApps.View.class, SlowApps.Service.class})
    public void anAppThatDoesNotSayItsNameDoesNotUncoverThePhone() throws Exception {
        SlowApps.startClock();
        try {
            for (String kind : new String[] {"unknown", "protected beside it"}) {
                for (String input : new String[] {"home", "back", "dismiss_notifications", "click"}) {
                    SlowApps.reset();
                    windows.clear();
                    windows.app("App", Node.of("com.example.app", "FrameLayout", 0, 0, 320, 470)
                            .add(Node.of("com.example.app", "Button", 0, 100, 320, 150).text("Go").click()));
                    publish();
                    if (service.blackScreen == null) start();
                    Runnable opens = () -> {
                        windows.clear();
                        windows.app("Other", Node.of("com.example.other", "FrameLayout", 0, 0, 320, 470));
                        SlowApps.takes("com.example.other", SlowApps.NEVER);
                        if (kind.startsWith("protected")) {
                            windows.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Private", new Rect(0, 0, 80, 100),
                                    Node.of("com.private.app", "View", 0, 0, 80, 100));
                        }
                        publish();
                    };
                    JSONObject reply;
                    if ("click".equals(input)) {
                        SlowApps.onInput(opens);
                        reply = call("click", new JSONObject().put("text", "Go"));
                    } else {
                        opens.run();
                        reply = call("global_action", new JSONObject().put("action", input).put("return_tree", false).put("settle", "none"));
                    }
                    shadowOf(Looper.getMainLooper()).idle();
                    boolean unknown = "unknown".equals(kind);
                    if (unknown || !"back".equals(input)) assertEquals(kind + input + reply, "sent", reply.optString("outcome"));
                    // A click ends with the look at the first app, which gave no answer: only names known from before count.
                    if (unknown || !"click".equals(input)) assertEquals(kind + input, unknown, service.blackScreen != null);
                }
            }
        } finally {
            SlowApps.reset();
            SlowApps.stopClock();
        }
    }

    @Test public void lockAndSecondaryProtectedWindowStopSession() {
        start();
        KeyguardManager keyguard = service.getSystemService(KeyguardManager.class);
        shadowOf(keyguard).setKeyguardLocked(true);
        service.onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOWS_CHANGED));
        assertNull(service.blackScreen);
        assertFalse(service.startBlackScreen());
        shadowOf(keyguard).setKeyguardLocked(false);
        start();
        windows.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Other", new Rect(0, 0, 80, 100),
                Node.of("com.private.app", "View", 0, 0, 80, 100));
        publish();
        service.onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOWS_CHANGED));
        assertNull(service.blackScreen);
        assertFalse(service.startBlackScreen());
    }

    @Test public void unbindingEndsTheSessionBeforeDestruction() {
        start();
        service.onUnbind(new android.content.Intent());
        assertNull(service.blackScreen);
        assertNull(PhoneAccessibilityService.instance);
        service.onServiceConnected();
        assertNull(service.blackScreen);
    }

    @Test public void closingAnOlderSessionDoesNotDismissANewOne() {
        BlackScreen old = start();
        service.onInterrupt();
        assertNull(service.blackScreen);
        BlackScreen current = start();
        service.dismissBlackScreen(old);
        assertSame(current, service.blackScreen);
        service.hideOverlay();
        assertNull(service.blackScreen);
    }

    // ------------------------------------------------------------ input goes through one pixel

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) public void onlyDownPixelsPassThrough() {
        Region region = BlackScreen.touchRegion(320, 470, 0, 123, 50, 319, 469);
        assertTrue(region.contains(0, 0));
        assertTrue(region.contains(122, 50));
        assertFalse(region.contains(123, 50));
        assertTrue(region.contains(124, 50));
        assertFalse(region.contains(319, 469));
        region = BlackScreen.touchRegion(320, 470, 1, 123, 50);
        assertFalse(region.contains(122, 51));
        assertTrue(region.contains(121, 50));
    }

    private FutureTask<BlackScreen.Pass> prepareGesture(BlackScreen screen) {
        return runGesture(() -> screen.allow(10, 30), null);
    }

    /** Runs action beside the main thread and lets Android report every gesture it sends as done. */
    private <T> FutureTask<T> runGesture(Callable<T> action, Runnable duringFirst) {
        FutureTask<T> task = new FutureTask<>(action);
        new Thread(task).start();
        int seen = 0;
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
        while (!task.isDone() && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(24));
            List<GestureDispatch> sent = shadowOf(service).getGesturesDispatched();
            if (seen < sent.size()) {
                GestureDispatch one = sent.get(seen);
                if (seen++ == 0 && duringFirst != null) duringFirst.run();
                if (one.callback() != null) one.callback().onCompleted(one.description());
            }
            java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(3));
        }
        return task;
    }

    private JSONObject input(String action, JSONObject params, Runnable duringFirst) throws Exception {
        return runGesture(() -> call(action, params.put("return_tree", false)), duringFirst).get(2, TimeUnit.SECONDS);
    }

    private static JSONObject at(int x, int y) throws Exception {
        return new JSONObject().put("x", x).put("y", y);
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void replacementWindowDuringRoutingRejectsTapBeforeDispatch() throws Exception {
        assertChangeRejectsTap("gesture_rejected", () -> {
            windows.clear().app("Dialog", Node.of("com.example.app", "Dialog", 0, 0, 320, 470));
            publish();
        });
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void newOccluderDuringRoutingRejectsTapEvenWithSameActiveWindow() throws Exception {
        assertChangeRejectsTap("obscured", () -> {
            AccessibilityWindowInfo app = service.getWindows().get(0);
            AccessibilityWindowInfo popup = windows.window(AccessibilityWindowInfo.TYPE_SYSTEM,
                    "Popup", new Rect(0, 0, 80, 80), Node.of("com.android.systemui", "View", 0, 0, 80, 80));
            shadowOf(service).setWindows(Arrays.asList(popup, app));
        });
    }

    private void assertChangeRejectsTap(String code, Runnable change) throws Exception {
        BlackScreen screen = start();
        service.duringWait = change;
        JSONObject reply = input("click", at(10, 30), null);
        assertTrue(reply.toString(), service.regionChecks >= 2);
        assertEquals(reply.toString(), "not_sent", reply.getString("outcome"));
        assertEquals(code, reply.getString("error_code"));
        assertTrue(shadowOf(service).getGesturesDispatched().isEmpty());
        shadowOf(Looper.getMainLooper()).idle();
        assertNull(ReflectionHelpers.getField(screen, "pass"));
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void whatHappensInTheOtherHalfDoesNotStopATap() throws Exception {
        split();
        BlackScreen screen = start();
        service.duringWait = () -> {
            // Another client opens an app in the left half at the same moment.
            AccessibilityWindowInfo right = service.getWindows().get(1);
            AccessibilityWindowInfo other = windows.window(AccessibilityWindowInfo.TYPE_APPLICATION, "New",
                    new Rect(0, 0, 160, 470), Node.of("com.example.new", "View", 0, 0, 160, 470));
            shadowOf(service).setWindows(Arrays.asList(other, right));
        };
        JSONObject reply = input("click", at(200, 130), null);
        assertEquals(reply.toString(), "sent", reply.getString("outcome"));
        assertEquals(1, shadowOf(service).getGesturesDispatched().size());
        shadowOf(Looper.getMainLooper()).idle();
        assertNull(ReflectionHelpers.getField(screen, "pass"));
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void aPinchAndAKeyOfTheKeyboardGoThroughToo() throws Exception {
        AccessibilityWindowInfo app = service.getWindows().get(0);
        AccessibilityWindowInfo keys = windows.window(AccessibilityWindowInfo.TYPE_INPUT_METHOD, "Keyboard",
                new Rect(0, 250, 320, 470), Node.of("com.example.ime", "View", 0, 250, 320, 470));
        shadowOf(service).setWindows(Arrays.asList(keys, app));
        start();
        JSONObject reply = input("click", at(40, 300), null);
        assertEquals(reply.toString(), "sent", reply.getString("outcome"));
        shadowOf(service).setWindows(Arrays.asList(app));
        reply = input("pinch", new JSONObject().put("scale", 1.5).put("center_x", 160).put("center_y", 200), null);
        assertEquals(reply.toString(), "sent", reply.getString("outcome"));
        assertEquals(2, shadowOf(service).getGesturesDispatched().get(1).description().getStrokeCount());
    }

    /** As when a key is tapped again and again. */
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void aSecondTapAtTheSamePixelWaitsUntilTheFirstWayIsClosed() throws Exception {
        start();
        assertEquals("sent", input("click", at(10, 30), null).getString("outcome"));
        service.stale = 3;
        JSONObject reply = input("click", at(10, 30), null);
        assertEquals(reply.toString(), "sent", reply.getString("outcome"));
        assertEquals("not taken for the new one", -1, service.stale);
        assertEquals(2, shadowOf(service).getGesturesDispatched().size());
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void aTapThatTheBlackScreenCaughtWasNotSent() throws Exception {
        BlackScreen screen = start();
        JSONObject reply = input("click", at(10, 30), () -> {
            MotionEvent event = MotionEvent.obtain(1000, 1000, MotionEvent.ACTION_DOWN, 10, 30, 0);
            screen.onTouchEvent(event);
            event.recycle();
        });
        assertEquals(reply.toString(), "not_sent", reply.getString("outcome"));
        assertEquals("gesture_rejected", reply.getString("error_code"));
        assertSame(screen, service.blackScreen);
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void rotationDuringHoldPreventsTheMoveStroke() throws Exception {
        BlackScreen screen = start();
        JSONObject reply = input("drag", new JSONObject().put("x1", 10).put("y1", 30).put("x2", 100).put("y2", 250)
                .put("hold_ms", 400), () -> screen.onSizeChanged(470, 320, 320, 470));
        assertEquals(reply.toString(), "unknown", reply.getString("outcome"));
        assertEquals("gesture_cancelled", reply.getString("error_code"));
        List<GestureDispatch> sent = shadowOf(service).getGesturesDispatched();
        assertEquals(2, sent.size());
        android.graphics.RectF way = new android.graphics.RectF();
        sent.get(1).description().getStroke(0).getPath().computeBounds(way, true);
        assertTrue("it only lifts the finger, " + way, way.width() < 5 && way.height() < 5);
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) public void refusesAnUnpublishedTouchRegion() {
        BlackScreen screen = start();
        service.neverReady = true;
        FutureTask<BlackScreen.Pass> task = prepareGesture(screen);
        Exception e = assertThrows(java.util.concurrent.ExecutionException.class, () -> task.get(1, TimeUnit.SECONDS));
        assertEquals("gesture_rejected", ((BridgeException) e.getCause()).code);
        shadowOf(Looper.getMainLooper()).idle();
        assertNull(ReflectionHelpers.getField(screen, "pass"));
        assertSame(screen, service.blackScreen);
    }

    /** As when the phone turns or the owner folds it while a gesture is on its way. */
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE) public void rotationCancelsTheTemporaryTouchRegion() throws Exception {
        BlackScreen screen = start();
        try (BlackScreen.Pass pass = prepareGesture(screen).get(1, TimeUnit.SECONDS)) {
            assertTrue(service.regionChecks >= 2);
            assertFalse(pass.intercepted);
            screen.onSizeChanged(470, 320, 320, 470);
            assertTrue(pass.intercepted);
            assertNull(ReflectionHelpers.getField(screen, "pass"));
            assertSame("and the phone stays covered", screen, service.blackScreen);
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void aGestureGoesOutWhenTheOwnerUncoversThePhoneMeanwhile() throws Exception {
        BlackScreen screen = start();
        service.duringWait = () -> service.closeBlackScreen(screen, true);
        JSONObject reply = input("click", at(10, 30), null);
        assertEquals(reply.toString(), "sent", reply.getString("outcome"));
        assertNull(service.blackScreen);
    }

    // ------------------------------------------------------------ the other edition's black screen

    /** The black screen of the other edition as Android lists it here, over what is there. */
    private AccessibilityWindowInfo coverByOther() {
        AccessibilityWindowInfo other = windows.window(AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY, AgentOverlay.WINDOW_TITLE,
                new Rect(0, 0, 320, 470), null);
        List<AccessibilityWindowInfo> all = new ArrayList<>(service.getWindows());
        all.remove(other);
        all.add(0, other);
        shadowOf(service).setWindows(all);
        service.otherCovers = true;
        return other;
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void noTouchGoesIntoTheBlackScreenOfTheOtherEdition() throws Exception {
        coverByOther();
        JSONObject drag = new JSONObject().put("x1", 10).put("y1", 30).put("x2", 100).put("y2", 250);
        Map<String, JSONObject> inputs = new HashMap<>();
        inputs.put("click", at(10, 30));
        inputs.put("scroll", new JSONObject(drag.toString()));
        inputs.put("drag", drag.put("hold_ms", 400));
        inputs.put("pinch", new JSONObject().put("scale", 1.5).put("center_x", 160).put("center_y", 200));
        for (String action : inputs.keySet()) {
            JSONObject reply = input(action, inputs.get(action), null);
            assertEquals(action + reply, "not_sent", reply.getString("outcome"));
            assertEquals(action + reply, "obscured", reply.getString("error_code"));
            assertTrue(action + reply, reply.getString("hint").contains("Only the user can end it"));
        }
        assertTrue(shadowOf(service).getGesturesDispatched().isEmpty());
        // The other one is no black screen of this edition, and is not told of as one.
        assertFalse(call("status", new JSONObject()).has("black_screen"));
        windows.clear().app("App", Node.of("com.example.app", "View", 0, 0, 320, 470));
        publish();
        assertEquals("sent", input("click", at(10, 30), null).getString("outcome"));
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void picturesComeFromBehindTheOtherEditionsBlackScreenToo() throws Exception {
        AccessibilityWindowInfo[] w = split();
        coverByOther();
        JSONObject both = service.takeScreenshotBase64(new JSONObject());
        assertEquals(RED, color(both, 80, 200));
        assertEquals(BLUE, color(both, 240, 200));
        assertTrue(both.getBoolean("black_screen"));
        assertEquals("not the black one", Arrays.asList(w[0].getId(), w[1].getId()), service.captured);
        JSONObject res = call("get_pixels", new JSONObject().put("points", new JSONArray().put(at(5, 5))));
        assertEquals(res.toString(), "#CC0000", res.getJSONArray("colors").getJSONObject(0).getString("hex").toUpperCase());
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void theOwnBlackScreenIsNotTakenForTheOtherOne() throws Exception {
        BlackScreen first = start();
        AccessibilityWindowInfo own = coverByOther(); // listed with the same title
        service.curtainAttached(first, own.getId());
        assertEquals("sent", input("click", at(10, 30), null).getString("outcome"));
        assertFalse("covered at that point", service.isReportedOpen(10, 30));
        // Ended and started again at once: the first one stays listed for some frames.
        service.closeBlackScreen(first, true);
        BlackScreen second = start();
        service.curtainAttached(second, own.getId() + 100);
        assertEquals("sent", input("click", at(60, 90), null).getString("outcome"));
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void anOpenPointOfTheOtherEditionsBlackScreenIsNotTheOwnOne() {
        BlackScreen screen = start();
        AccessibilityWindowInfo other = coverByOther();
        shadowOf(other).setBoundsInScreen(new Rect(0, 100, 320, 470));
        service.curtainAttached(screen, other.getId() + 1);
        assertFalse(service.isReportedOpen(10, 30));
        service.curtainAttached(screen, other.getId());
        assertTrue(service.isReportedOpen(10, 30));
    }

    /** A phone that lists windows without touches lists this service's own light as well. */
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void aListedIndicatorIsNoBlackScreen() throws Exception {
        int id = service.overlayActionStart("Example", "click", "a");
        shadowOf(Looper.getMainLooper()).idle();
        View own = ReflectionHelpers.getField(ReflectionHelpers.getField(service, "overlay"), "view");
        AccessibilityWindowInfo light = coverByOther();
        service.otherCovers = false;
        assertEquals("obscured", input("click", at(10, 30), null).getString("error_code"));
        ReflectionHelpers.setField(ReflectionHelpers.getField(own, "mAttachInfo"), "mAccessibilityWindowId", light.getId());
        assertEquals("sent", input("click", at(10, 30), null).getString("outcome"));
        assertEquals(GREEN, color(service.takeScreenshotBase64(new JSONObject()), 100, 100));
        service.overlayActionEnd(id, "a", 0);
    }

    // ------------------------------------------------------------ what an agent sees

    private static int color(JSONObject picture, int x, int y) throws Exception {
        byte[] jpeg = Base64.decode(picture.getString("base64"), Base64.DEFAULT);
        int c = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length).getPixel(x, y);
        // JPEG: near enough to one of the colours of this test
        for (int known : new int[] { RED, BLUE, GREEN, Color.BLACK }) {
            if (Math.abs(Color.red(c) - Color.red(known)) + Math.abs(Color.green(c) - Color.green(known))
                    + Math.abs(Color.blue(c) - Color.blue(known)) < 40) return known;
        }
        return c;
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void eachHalfOfASplitScreenAndTheWholeAreDrawnFromTheirWindows() throws Exception {
        AccessibilityWindowInfo[] w = split();
        BlackScreen screen = start();
        JSONObject right = service.takeScreenshotBase64(new JSONObject().put("window", "right"));
        assertEquals("only what was asked for", Arrays.asList(w[1].getId()), service.captured);
        assertEquals(BLUE, color(right, 80, 200));
        assertTrue(right.getBoolean("black_screen"));
        service.captured.clear();
        JSONObject left = service.takeScreenshotBase64(new JSONObject().put("window", "left"));
        assertEquals(Arrays.asList(w[0].getId()), service.captured);
        assertEquals(RED, color(left, 80, 200));
        JSONObject both = service.takeScreenshotBase64(new JSONObject());
        assertEquals(RED, color(both, 80, 200));
        assertEquals(BLUE, color(both, 240, 200));
        assertFalse(both.has("left_black"));
        assertSame(screen, service.blackScreen);
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void pixelsComeFromBehindTheBlackScreen() throws Exception {
        split();
        start();
        JSONObject res = call("get_pixels", new JSONObject().put("points", new JSONArray().put(at(5, 5)).put(at(300, 5))));
        assertEquals(res.toString(), "#CC0000", res.getJSONArray("colors").getJSONObject(0).getString("hex").toUpperCase());
        assertEquals(res.toString(), "#0000CC", res.getJSONArray("colors").getJSONObject(1).getString("hex").toUpperCase());
        assertTrue(res.getBoolean("black_screen"));
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void aKeyboardLiesOverItsAppAndSecretWindowsStayBlack() throws Exception {
        AccessibilityWindowInfo app = service.getWindows().get(0);
        AccessibilityWindowInfo keys = windows.window(AccessibilityWindowInfo.TYPE_INPUT_METHOD, "Keyboard",
                new Rect(0, 250, 320, 470), Node.of("com.example.ime", "View", 0, 250, 320, 470));
        shadowOf(service).setWindows(Arrays.asList(keys, app));
        service.colors.put(keys.getId(), BLUE);
        start();
        JSONObject res = service.takeScreenshotBase64(new JSONObject());
        assertEquals(RED, color(res, 100, 100));
        assertEquals(BLUE, color(res, 100, 400));
        service.refusals.put(app.getId(), AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW);
        res = service.takeScreenshotBase64(new JSONObject());
        assertEquals(Color.BLACK, color(res, 100, 100));
        assertEquals(BLUE, color(res, 100, 400));
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void aPictureSaysWhereNoWindowIsListed() throws Exception {
        windows.clear().window(AccessibilityWindowInfo.TYPE_APPLICATION, "Dialog", new Rect(40, 150, 280, 300),
                Node.of("com.example.app", "Dialog", 40, 150, 280, 300));
        publish();
        start();
        JSONObject res = service.takeScreenshotBase64(new JSONObject());
        assertEquals(RED, color(res, 100, 200));
        assertEquals(Color.BLACK, color(res, 100, 50));
        assertEquals(res.toString(), 470, res.getJSONArray("left_black").getInt(3));
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void aWindowWhoseAnswerGotLostIsAskedForAgain() throws Exception {
        AccessibilityWindowInfo[] w = split();
        start();
        service.lost = 1;
        JSONObject res = service.takeScreenshotBase64(new JSONObject());
        assertEquals(Arrays.asList(w[0].getId(), w[1].getId(), w[0].getId()), service.captured);
        assertEquals(RED, color(res, 80, 200));
        assertEquals(BLUE, color(res, 240, 200));
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void aWindowThatIsNotHandedOutIsLeftBlackAndSaid() throws Exception {
        AccessibilityWindowInfo[] w = split();
        start();
        service.refusals.put(w[1].getId(), AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_WINDOW);
        JSONObject res = service.takeScreenshotBase64(new JSONObject());
        assertEquals("looked again", 4, service.captured.size());
        assertEquals(RED, color(res, 80, 200));
        assertEquals(Color.BLACK, color(res, 240, 200));
        assertEquals("[160,0,320,470]", res.getJSONArray("left_black").toString());
        BridgeException e = assertThrows(BridgeException.class,
                () -> service.takeScreenshotBase64(new JSONObject().put("window", "right")));
        assertEquals("screenshot_failed", e.code);
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void aPictureOfAScreenThatWasUncoveredMeanwhileIsRight() throws Exception {
        BlackScreen screen = start();
        service.takeScreenshotBase64(new JSONObject());
        assertSame(screen, service.blackScreen);
        service.dismissDuringCapture = true;
        assertEquals(RED, color(service.takeScreenshotBase64(new JSONObject()), 100, 100));
        assertNull(service.blackScreen);
        assertEquals(GREEN, color(service.takeScreenshotBase64(new JSONObject()), 100, 100));
    }

    @Test @Config(sdk = 33) public void neverExposeDisplayOnAndroid13() throws Exception {
        BlackScreen screen = start();
        BridgeException e = assertThrows(BridgeException.class, () -> service.takeScreenshotBase64(new JSONObject()));
        assertEquals("unsupported", e.code);
        assertEquals("unsupported", call("get_pixels", new JSONObject().put("points", new JSONArray().put(at(5, 5)))).getString("error_code"));
        assertSame(screen, service.blackScreen);
        assertTrue(service.captured.isEmpty());
    }

    @Test public void whatAndroidReportsOfTheBlackScreenItselfIsNoChangeOfTheScreen() {
        BlackScreen screen = start();
        // A phone gives the window its id a frame after it was shown.
        service.curtainAttached(screen, 77);
        long before = ReflectionHelpers.getField(service, "lastUiEventAt");
        SystemClock.setCurrentTimeMillis(SystemClock.uptimeMillis() + 50);
        AccessibilityEvent event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED);
        shadowOf(event).setWindowId(77);
        service.onAccessibilityEvent(event);
        assertEquals(before, (long) ReflectionHelpers.getField(service, "lastUiEventAt"));
        shadowOf(event).setWindowId(78);
        service.onAccessibilityEvent(event);
        assertNotEquals(before, (long) ReflectionHelpers.getField(service, "lastUiEventAt"));
    }

    @Test public void statusAndTreeSayItIsOnAndNeverListIt() throws Exception {
        assertFalse(call("status", new JSONObject()).has("black_screen"));
        start();
        JSONObject status = call("status", new JSONObject());
        assertTrue(status.toString(), status.optBoolean("black_screen"));
        assertTrue("the display is on", status.getBoolean("screen_on"));
        JSONObject tree = call("get_tree", new JSONObject()).getJSONObject("screen");
        assertTrue(tree.getBoolean("black_screen"));
        assertFalse(tree.toString(), tree.toString().contains(AgentOverlay.WINDOW_TITLE));
        service.dismissBlackScreen(service.blackScreen);
        assertFalse(call("get_tree", new JSONObject()).getJSONObject("screen").has("black_screen"));
    }
}
