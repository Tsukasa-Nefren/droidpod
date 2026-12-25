package me.hyunseob.droidpod;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Looper;
import android.os.PersistableBundle;
import android.os.SystemClock;
import android.view.WindowManager;
import java.time.Duration;
import java.util.Collections;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;

@RunWith(RobolectricTestRunner.class)
public class ClipboardTest {
    private A11y ax;
    private Bridge bridge;
    private ClipboardManager cm;

    @Before public void setup() {
        TestApp.reset();
        A11y.reset();
        ax = new A11y();
        PhoneAccessibilityService.instance = ax.service;
        bridge = new Bridge(new Transcript());
        cm = TestApp.app().getSystemService(ClipboardManager.class);
    }

    @Test public void writesOnlyOnExplicitValidRequest() throws Exception {
        String body = "{\"action\":\"write\",\"text\":\"한글 ✨\"}";
        JSONObject result = bridge.dispatch("clipboard", body);
        assertEquals(result.toString(), "sent", result.optString("outcome"));
        assertFalse(result.has("text"));
        assertEquals("한글 ✨", ClipboardActivity.readFocused(TestApp.app()).getString("text"));
        assertFalse(bridge.dispatch("status", "{}").toString().contains("한글"));
        for (String bad : new String[]{"{}", "{\"action\":\"read\",\"text\":\"oops\"}",
                "{\"action\":\"write\"}", "{\"action\":\"write\",\"text\":42}"}) {
            assertEquals("invalid_args", bridge.dispatch("clipboard", bad).optString("error_code"));
        }
        TestApp.prefs().edit().putBoolean(Prefs.KEY_PAUSED, true).commit();
        assertEquals("paused", bridge.dispatch("clipboard", body.replace("한글", "oops")).optString("error_code"));
        assertEquals("한글 ✨", cm.getPrimaryClip().getItemAt(0).getText().toString());
    }

    private FutureTask<JSONObject> read;

    private Intent startRead() throws Exception {
        read = new FutureTask<>(() ->
                bridge.dispatch("clipboard", "{\"action\":\"read\"}"));
        new Thread(read).start();
        Intent started;
        while ((started = shadowOf(TestApp.app()).getNextStartedActivity()) == null && !read.isDone()) {
            Thread.sleep(5);
        }
        assertNotNull(started);
        assertEquals(ClipboardActivity.class.getName(), started.getComponent().getClassName());
        return started;
    }

    @Test public void readsEvenWhenDestructionLags() throws Exception {
        cm.setPrimaryClip(ClipData.newPlainText("", "read me"));
        ActivityController<ClipboardActivity> activity =
                Robolectric.buildActivity(ClipboardActivity.class, startRead()).setup();
        activity.get().onWindowFocusChanged(true);
        assertTrue(activity.get().isFinishing());
        JSONObject result = read.get(3, TimeUnit.SECONDS);
        activity.pause().stop().destroy();
        assertEquals(result.toString(), "read me", result.optString("text"));
    }

    /** Android lists the window a little after it has closed, and what comes next was refused for DroidPod's own screen. */
    @Test public void theNextCallDoesNotFindTheWindow() throws Exception {
        cm.setPrimaryClip(ClipData.newPlainText("", "read me"));
        ax.app("App", Node.of("example.app", "View", 0, 0, 320, 470));
        Intent started = startRead();
        ax.app("DroidPod", Node.of(BridgeService.PACKAGE, "View", 0, 0, 1, 1));
        ActivityController<ClipboardActivity> activity = Robolectric.buildActivity(ClipboardActivity.class, started).setup();
        activity.get().onWindowFocusChanged(true);
        activity.pause().stop().destroy();
        Thread.sleep(700);
        assertFalse("answered with the window still listed", read.isDone());
        ax.clear();
        ax.app("App", Node.of("example.app", "View", 0, 0, 320, 470));
        assertEquals("read me", read.get(1, TimeUnit.SECONDS).optString("text"));
    }

    /** The first window of a phone under load takes its time. */
    @Test public void waitsForASlowPhone() throws Exception {
        cm.setPrimaryClip(ClipData.newPlainText("", "read me"));
        ActivityController<ClipboardActivity> activity =
                Robolectric.buildActivity(ClipboardActivity.class, startRead()).setup();
        Thread.sleep(2500);
        assertFalse(read.isDone());
        activity.get().onWindowFocusChanged(true);
        activity.pause().stop().destroy();
        assertEquals("read me", read.get(3, TimeUnit.SECONDS).optString("text"));
    }

    /** Not longer than the call has, though, and the next call does not find the window still there. */
    @Test public void withoutTheFocusNothingIsReadAndTheWindowGoes() throws Exception {
        cm.setPrimaryClip(ClipData.newPlainText("", "read me"));
        FutureTask<JSONObject> call = new FutureTask<>(() ->
                ClipboardActivity.read(TestApp.app(), SystemClock.uptimeMillis() + 1000));
        new Thread(call).start();
        Intent started;
        while ((started = shadowOf(TestApp.app()).getNextStartedActivity()) == null) Thread.sleep(5);
        ActivityController<ClipboardActivity> activity = Robolectric.buildActivity(ClipboardActivity.class, started).setup();
        WindowManager.LayoutParams window = activity.get().getWindow().getAttributes();
        assertEquals("1x1", window.width + "x" + window.height);
        assertTrue("touches go to the app below", (window.flags & WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL) != 0);
        Thread.sleep(1200);
        assertFalse("answered with the window still there", call.isDone());
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1));
        assertTrue(activity.get().isFinishing());
        activity.pause().stop().destroy();
        try {
            call.get(3, TimeUnit.SECONDS);
            fail("read without the focus");
        } catch (ExecutionException e) {
            BridgeException refused = (BridgeException) e.getCause();
            assertEquals("clipboard_unavailable", refused.code);
            assertTrue(refused.getMessage(), refused.getMessage().contains("not read"));
        }
    }

    @Test public void saysWhenThereIsNoText() throws Exception {
        for (ClipData clip : new ClipData[] {null, ClipData.newRawUri("", Uri.parse("content://example/picture"))}) {
            if (clip == null) cm.clearPrimaryClip();
            else cm.setPrimaryClip(clip);
            ActivityController<ClipboardActivity> activity =
                    Robolectric.buildActivity(ClipboardActivity.class, startRead()).setup();
            activity.get().onWindowFocusChanged(true);
            activity.pause().stop().destroy();
            JSONObject result = read.get(3, TimeUnit.SECONDS);
            assertEquals(result.toString(), "clipboard_empty", result.optString("error_code"));
            assertEquals("not_sent", result.optString("outcome"));
        }
    }

    @Test public void lateLaunchCannotConsumeNextRead() throws Exception {
        Intent late = startRead();
        assertEquals("clipboard_unavailable", read.get(8, TimeUnit.SECONDS).getString("error_code"));
        Intent current = startRead();
        ActivityController<ClipboardActivity> old = Robolectric.buildActivity(ClipboardActivity.class, late).create();
        assertTrue(old.get().isFinishing());
        old.destroy();
        TestApp.prefs().edit().putBoolean(Prefs.KEY_PAUSED, true).commit();
        ActivityController<ClipboardActivity> activity = Robolectric.buildActivity(ClipboardActivity.class, current).setup();
        activity.get().onWindowFocusChanged(true);
        activity.pause().stop().destroy();
        assertEquals("paused", read.get(3, TimeUnit.SECONDS).getString("error_code"));
    }

    @Test public void disconnectedBeforeFocus() throws Exception {
        Intent started = startRead();
        PhoneAccessibilityService.instance = null;
        ActivityController<ClipboardActivity> activity = Robolectric.buildActivity(ClipboardActivity.class, started).setup();
        activity.get().onWindowFocusChanged(true);
        activity.pause().stop().destroy();
        assertEquals("accessibility_disabled", read.get(3, TimeUnit.SECONDS).getString("error_code"));
    }

    @Test public void refusesBothActionsOverProtectedApp() throws Exception {
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, "example.privateapp").commit();
        ax.app("Private", Node.of("example.privateapp", "View", 0, 0, 320, 470));
        for (String args : new String[]{"{\"action\":\"read\"}", "{\"action\":\"write\",\"text\":\"x\"}"}) {
            assertEquals("blocked_app", bridge.dispatch("clipboard", args).getString("error_code"));
        }
    }

    /** The address of an edition has the name of the DroidPod beside it in it. */
    @Test public void readsTheNameOfAnotherDroidPod() throws Exception {
        TestApp.allow(true, true, true, true);
        ShadeRowsTest.anotherDroidPod();
        for (String text : new String[] {"https://droidpod-fold6.tail1234.ts.net/mcp", "DroidPod"}) {
            cm.setPrimaryClip(ClipData.newPlainText("", text));
            assertEquals(text, ClipboardActivity.readFocused(TestApp.app()).getString("text"));
        }
    }

    @Test public void protectsSecretsAndSensitiveClips() throws Exception {
        TestApp.prefs().edit().putString(Prefs.KEY_AUTHKEY, "saved-key")
                .putString(Prefs.KEY_WEBHOOK_SECRET, "webhook-secret").commit();
        ReflectionHelpers.setStaticField(NotificationBridgeService.class, "protectedTexts",
                Collections.singleton("private message"));
        for (String text : new String[]{"code " + Prefs.getPairingCode(TestApp.app()), "sensitive",
                "config tskey-auth-example", "prefix saved-key", "webhook-secret", "private message"}) {
            ClipData clip = ClipData.newPlainText("", text);
            if (text.equals("sensitive")) {
                PersistableBundle extras = new PersistableBundle();
                extras.putBoolean("android.content.extra.IS_SENSITIVE", true);
                clip.getDescription().setExtras(extras);
            }
            cm.setPrimaryClip(clip);
            try {
                ClipboardActivity.readFocused(TestApp.app());
                fail("returned a protected clip");
            } catch (BridgeException e) {
                assertEquals("clipboard_protected", e.code);
            }
        }
    }
}
