package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Looper;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityWindowInfo;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

/** What the main thread does while an app that has not said its name yet hangs: it can be a protected one. */
@RunWith(RobolectricTestRunner.class)
@Config(shadows = {SlowApps.Window.class, SlowApps.View.class, SlowApps.Service.class})
public class GlanceTest {
    private static final String APP = "com.example.app", NEW = "com.example.other", VAULT = "com.x8bit.bitwarden";

    private A11y windows;
    private PhoneAccessibilityService service;

    @Before
    public void connect() {
        TestApp.reset();
        A11y.reset();
        SlowApps.reset();
        TestApp.prefs().edit().putBoolean(Prefs.KEY_SETUP_COMPLETED, true).putBoolean(Prefs.KEY_SENSITIVE_GUARD, true)
                .putString(Prefs.KEY_GUARD_APPS, VAULT).commit();
        BridgeState.update(e -> e.serviceRunning = true);
        fresh();
    }

    private void fresh() {
        if (service != null) service.onDestroy();
        windows = new A11y();
        service = windows.service;
        windows.app("App", Node.of(APP, "View", 0, 0, 320, 470));
        service.onServiceConnected();
        pass(0);
    }

    @After
    public void disconnect() {
        service.onDestroy();
        SlowApps.reset();
        pass(0);
    }

    private static void pass(long ms) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms));
    }

    private AccessibilityWindowInfo opens(String pkg) {
        AccessibilityWindowInfo w = windows.window(AccessibilityWindowInfo.TYPE_APPLICATION, "New", new Rect(160, 0, 320, 470),
                Node.of(pkg, "View", 160, 0, 320, 470));
        SlowApps.takes(pkg, SlowApps.NEVER);
        return w;
    }

    /** @return how long the main thread was busy with it, on the test's clock and on the real one */
    private long event(int type, String pkg) {
        AccessibilityEvent e = AccessibilityEvent.obtain(type);
        if (pkg != null) {
            e.setClassName("android.widget.Toast");
            e.setPackageName(pkg);
            e.getText().add("Copied");
        }
        long at = SystemClock.uptimeMillis(), real = System.nanoTime();
        service.onAccessibilityEvent(e);
        return SystemClock.uptimeMillis() - at + (System.nanoTime() - real) / 1_000_000;
    }

    private void changed(String what) {
        long took = event(AccessibilityEvent.TYPE_WINDOWS_CHANGED, null);
        assertTrue(what + ": an event held up the main thread for " + took + " ms", took < 1000);
    }

    /** The black screen ends the process when the main thread stands still for five seconds, twice in a row. */
    @Test
    public void theBlackScreenStaysUntilTheAppSaysThatItIsProtected() {
        for (String pkg : new String[] {NEW, VAULT}) {
            fresh();
            assertTrue(service.startBlackScreen());
            opens(pkg);
            SlowApps.asked(pkg);
            for (int i = 0; i < 5; i++) changed(pkg);
            assertEquals("one question for all of them", 1, SlowApps.asked(pkg));
            pass(20_000);
            assertNotNull("not known to be protected", service.blackScreen);
            SlowApps.reset(); // the app answers again, and no event tells
            pass(1500);
            assertEquals(pkg, VAULT.equals(pkg), service.blackScreen == null);
        }
    }

    @Test
    public void theBlackScreenStartsBesideAnAppThatHangs() {
        opens(VAULT);
        long at = SystemClock.uptimeMillis();
        assertTrue(service.startBlackScreen());
        assertTrue("the tap waited", SystemClock.uptimeMillis() - at < 1000);
        SlowApps.reset();
        pass(300);
        assertNull(service.blackScreen);
        assertFalse("known by now", service.startBlackScreen());
    }

    @Test
    public void theIndicatorAndTheDisplayWaitOnlyAMomentForTheName() {
        for (String pkg : new String[] {NEW, VAULT, null}) {
            fresh();
            service.overlayActionStart("Claude", "click", "c");
            service.screenHold.sent(service.screenHold.generation(), 30_000);
            pass(100);
            assertTrue(overlay().isShown() && held());
            opens(pkg == null ? NEW : pkg);
            changed(pkg);
            pass(3000);
            assertTrue("it may only be slow", overlay().isShown() && held());
            if (pkg != null) SlowApps.reset();
            pass(pkg == null ? 3000 : 300);
            boolean stays = NEW.equals(pkg);
            assertEquals(pkg + " indicator", stays, overlay().isShown());
            assertEquals(pkg + " display", stays, held());
        }
    }

    /** No agent is at work. The user leaves the protected app for two others. One hangs, and can be a protected one as well. */
    @Test
    public void aProtectedAppIsLeftOnlyOnceTheNextOnesHaveSaidTheirNames() {
        windows.clear().app("Vault", Node.of(VAULT, "View", 0, 0, 320, 470));
        assertEquals(VAULT, service.sensitiveOnScreen());
        windows.clear().app("App", Node.of(APP, "View", 0, 0, 160, 470));
        opens(NEW);
        changed("hangs");
        assertEquals("still the one in front", VAULT, ReflectionHelpers.getField(service, "lastAppPackage"));
        SlowApps.reset();
        pass(300);
        changed("answers");
        assertEquals(APP, ReflectionHelpers.getField(service, "lastAppPackage"));
    }

    private boolean held() {
        return ReflectionHelpers.getField(service.screenHold, "lock") != null;
    }

    private AgentOverlay overlay() {
        return ReflectionHelpers.getField(service, "overlay");
    }

    /** A message can be about the protected app beside it, also when that one has said nothing before it closed. */
    @Test
    public void aToastIsKeptOnceTheAppHasSaidItsName() {
        for (String kind : new String[] {"harmless", "protected", "closes", "named", "silent"}) {
            fresh();
            ToastLog.clear();
            ToastLog.Watch watch = ToastLog.begin("c", null, true);
            AccessibilityWindowInfo w = opens("protected".equals(kind) || "named".equals(kind) ? VAULT : NEW);
            long took = event(AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED, APP);
            assertTrue(kind + took, took < 1000);
            assertFalse(kind, ToastLog.waiting(watch));
            if ("silent".equals(kind)) pass(6000);
            if ("named".equals(kind)) {
                // A call learns it, and the app closes before the next look.
                SlowApps.reset();
                assertEquals(VAULT, service.sensitiveOnScreen());
            }
            if ("closes".equals(kind) || "named".equals(kind)) {
                windows.clear();
                windows.app("App", Node.of(APP, "View", 0, 0, 320, 470));
            }
            SlowApps.reset();
            pass(1000);
            assertEquals(kind + w, "harmless".equals(kind), ToastLog.waiting(watch));
        }
    }

    @Test
    public void theClipboardIsReadOnceTheAppHasSaidItsName() throws Exception {
        TestApp.app().getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("", "read me"));
        for (String kind : new String[] {"harmless", "protected", "silent"}) {
            fresh();
            FutureTask<JSONObject> read = new FutureTask<>(() ->
                    ClipboardActivity.read(TestApp.app(), SystemClock.uptimeMillis() + 5000));
            new Thread(read).start();
            Intent started;
            while ((started = shadowOf(TestApp.app()).getNextStartedActivity()) == null) Thread.sleep(5);
            opens("protected".equals(kind) ? VAULT : NEW);
            ActivityController<ClipboardActivity> activity = Robolectric.buildActivity(ClipboardActivity.class, started).setup();
            long at = SystemClock.uptimeMillis(), real = System.nanoTime();
            activity.get().onWindowFocusChanged(true);
            long took = SystemClock.uptimeMillis() - at + (System.nanoTime() - real) / 1_000_000;
            assertTrue(kind + " held up the main thread for " + took, took < 1000);
            assertFalse(kind, activity.get().isFinishing());
            if (!"silent".equals(kind)) SlowApps.reset();
            pass("silent".equals(kind) ? 6000 : 300);
            assertTrue(kind, activity.get().isFinishing());
            activity.pause().stop().destroy();
            windows.clear();
            String end;
            try {
                end = read.get(3, TimeUnit.SECONDS).optString("text");
            } catch (ExecutionException e) {
                end = e.getCause() instanceof BridgeException ? ((BridgeException) e.getCause()).code : e.getCause().getClass().getSimpleName();
            }
            assertEquals(kind, "harmless".equals(kind) ? "read me" : "protected".equals(kind) ? "blocked_app" : "AppSlow", end);
            SlowApps.reset();
        }
    }

    /** A handle that ran out protects nothing: the windows are looked at only while one can still be used. */
    @Test
    public void aPictureThatRanOutIsNoReasonToLook() {
        for (boolean fresh : new boolean[] {true, false}) {
            fresh();
            service.images.put("c", new byte[1000], 1L);
            if (!fresh) pass(ImageStore.TTL_MS);
            opens(NEW);
            SlowApps.asked(NEW);
            changed("usable " + fresh);
            assertEquals("usable " + fresh, fresh, SlowApps.asked(NEW) > 0);
            assertEquals("usable " + fresh, fresh, service.isGlanceNeeded());
            assertEquals("goes on looking", fresh, !shadowOf(Looper.getMainLooper()).getNextScheduledTaskTime().isZero());
        }
    }

    @Test
    public void noScreenshotIsHandedOutBesideAnAppThatHangs() throws Exception {
        String id = service.images.put("c", new byte[] {(byte) 0xff, (byte) 0xd8, 1, (byte) 0xff, (byte) 0xd9}, 1000L);
        byte[] body = new JSONObject().put("caller_id", "c").put("file_id", id).toString().getBytes(StandardCharsets.UTF_8);
        opens(NEW);
        long at = SystemClock.uptimeMillis();
        LocalLink.Answer answer = PhoneFiles.handleBinaryDownload(TestApp.app(), service, body);
        assertTrue("one question " + (SystemClock.uptimeMillis() - at), SystemClock.uptimeMillis() - at <= 5000);
        assertEquals("app_slow", new JSONObject(new String(answer.body, StandardCharsets.UTF_8)).optString("error_code"));
        assertEquals(503, answer.status);
        SlowApps.reset();
        assertEquals(200, PhoneFiles.handleBinaryDownload(TestApp.app(), service, body).status);
    }

    /** What is looked at between the hold and the move of a drag can wait for an app as well. */
    @Test
    public void aDragGoesOnBesideTheMainThread() {
        SlowApps.heldOn = null;
        SlowApps.startClock();
        JSONObject r = new RpcDispatcher(service).dispatch("drag", json("{\"x1\":100,\"y1\":400,\"x2\":100,\"y2\":200,\"hold_ms\":600,\"settle\":\"none\"}"),
                SystemClock.uptimeMillis() + 10_000, "Claude", 0);
        SlowApps.stopClock();
        assertEquals(r.toString(), "sent", r.optString("outcome"));
        assertNotNull("on the main thread", SlowApps.heldOn);
        assertNotSame(Looper.getMainLooper(), SlowApps.heldOn.getLooper());
    }

    private static JSONObject json(String s) {
        try {
            return new JSONObject(s);
        } catch (JSONException e) {
            throw new AssertionError(e);
        }
    }
}
