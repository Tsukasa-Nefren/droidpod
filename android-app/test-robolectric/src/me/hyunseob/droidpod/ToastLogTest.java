package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.robolectric.Shadows.shadowOf;

import android.app.Notification;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.os.UserHandle;
import android.service.notification.StatusBarNotification;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.util.ReflectionHelpers;

/** Who hears of a short message (toast), and who does not (ToastLog). */
@RunWith(RobolectricTestRunner.class)
public class ToastLogTest {
    private static final String MAIL = "com.example.mail", SHOP = "com.example.shop";
    private static final String BANK = "com.x8bit.bitwarden";
    private static final String A = "client_a", B = "client_b";

    private A11y a;
    private RpcDispatcher rpc;
    /** What the app does when its button is pressed. */
    private Runnable whenPressed = () -> { };

    /** Mail on the left, the shop on the right, each with a Send button. */
    @Before
    public void twoAppsSideBySide() {
        TestApp.reset();
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, BANK).commit();
        A11y.reset();
        a = new A11y();
        PhoneAccessibilityService.instance = a.service;
        rpc = new RpcDispatcher(a.service);
        shadowOf(TestApp.app().getSystemService(PowerManager.class)).setIsInteractive(true);
        show(MAIL, SHOP);
    }

    private void show(String left, String right) {
        a.clear();
        AccessibilityWindowInfo w = half(left, 0);
        shadowOf(w).setActive(true);
        shadowOf(w).setFocused(true);
        shadowOf(a.service).setRootInActiveWindow(w.getRoot());
        half(right, 160);
    }

    private AccessibilityWindowInfo half(String pkg, int x) {
        Node send = Node.of(pkg, "Button", x + 10, 100, x + 150, 160).text("Send").click();
        shadowOf(send.info).setOnPerformActionListener((action, args) -> {
            if (action == AccessibilityNodeInfo.ACTION_CLICK) whenPressed.run();
            return true;
        });
        return a.window(AccessibilityWindowInfo.TYPE_APPLICATION, pkg, new Rect(x, 0, x + 160, 470),
                Node.of(pkg, "FrameLayout", x, 0, x + 160, 470).add(send));
    }

    private void toast(String pkg, String text) {
        AccessibilityEvent e = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED);
        e.setClassName("android.widget.Toast");
        e.setPackageName(pkg);
        e.getText().add(text);
        a.service.onAccessibilityEvent(e);
    }

    private JSONObject call(String client, String action, String params) {
        try {
            return rpc.dispatch(action, new JSONObject(params).put(RpcDispatcher.PARAM_CALLER_ID, client),
                    SystemClock.uptimeMillis() + 10_000, client, 30_000);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static String heard(JSONObject result) {
        return result.has("messages") ? result.optJSONArray("messages").toString() : "";
    }

    private static String message(String pkg, String text) {
        return "[{\"package\":\"" + pkg + "\",\"text\":\"" + text + "\"}]";
    }

    /** Presses Send in the window of an app; the toast of that press comes at once. */
    private JSONObject press(String client, String app) {
        return call(client, "click", "{\"text\":\"Send\",\"window\":\"" + app + "\",\"settle\":\"none\"}");
    }

    private JSONObject look(String client, String window) {
        return call(client, "get_tree", window == null ? "{\"settle\":\"none\"}"
                : "{\"settle\":\"none\",\"window\":\"" + window + "\"}");
    }

    private static void later(long ms) {
        ShadowSystemClock.advanceBy(Duration.ofMillis(ms));
    }

    @Test
    public void aMessageComesWithTheInputOrTheNextCallOnce() {
        whenPressed = () -> toast(MAIL, "Upload failed: quota exceeded");
        JSONObject out = press(A, MAIL);
        assertEquals(out.toString(), "sent", out.optString("outcome"));
        assertEquals(message(MAIL, "Upload failed: quota exceeded"), heard(out));
        assertEquals("only once", "", heard(look(A, MAIL)));

        // One that takes a few seconds, for the next look or wait.
        later(5_000);
        toast(MAIL, "Sync ended with errors");
        assertEquals("a look at the other half says nothing of it", "", heard(look(A, SHOP)));
        assertEquals(message(MAIL, "Sync ended with errors"),
                heard(call(A, "wait", "{\"text\":\"Send\",\"window\":\"" + MAIL + "\",\"timeout_ms\":0}")));
        assertEquals("", heard(look(A, null)));

        // The same words again are news again, told once however often they came.
        whenPressed = () -> { toast(MAIL, "Saved"); toast(MAIL, "Saved"); };
        assertEquals(message(MAIL, "Saved"), heard(press(A, MAIL)));
        assertEquals(message(MAIL, "Saved"), heard(press(A, MAIL)));
    }

    @Test
    public void eachAgentHearsOfItsOwnWindow() {
        whenPressed = () -> { toast(MAIL, "Mail sent"); toast(SHOP, "Order placed"); };
        assertEquals(message(MAIL, "Mail sent"), heard(press(A, MAIL)));
        assertEquals("not even when it looks at everything", "", heard(look(A, null)));

        whenPressed = () -> { };
        press(B, SHOP);
        toast(SHOP, "Out of stock");
        toast(MAIL, "Draft saved");
        assertEquals("", heard(look(A, SHOP)));
        assertEquals(message(MAIL, "Draft saved"), heard(look(A, null)));
        assertEquals(message(SHOP, "Out of stock"), heard(look(B, SHOP)));
        assertEquals("", heard(look(B, null)));
    }

    @Test
    public void theAppAWindowEndsUpWithCounts() {
        whenPressed = () -> { show(SHOP, "com.example.maps"); toast(SHOP, "Welcome back"); toast("com.example.maps", "No GPS"); };
        assertEquals(message(SHOP, "Welcome back"),
                heard(call(A, "click", "{\"text\":\"Send\",\"window\":\"left\",\"settle\":\"none\"}")));
        toast(SHOP, "2 new offers");
        assertEquals(message(SHOP, "2 new offers"), heard(look(A, "left")));
    }

    @Test
    public void theWholeScreenBelongsToWhoUsedItLast() {
        String send = "{\"text\":\"Send\",\"settle\":\"none\",\"window\":null}";
        call(A, "click", send);
        call(B, "click", send);
        toast(MAIL, "Mail sent");
        assertEquals("", heard(look(A, null)));
        assertEquals(message(MAIL, "Mail sent"), heard(look(B, null)));

        // An agent that has just left its window does not lose what its app still says ...
        press(A, SHOP);
        PhoneAccessibilityService.lastPackage = MAIL;
        call(B, "click", send);
        toast(SHOP, "Order placed");
        assertEquals("", heard(look(B, null)));
        assertEquals(message(SHOP, "Order placed"), heard(look(A, SHOP)));
        // ... until another one works in that app.
        PhoneAccessibilityService.lastPackage = SHOP;
        call(B, "click", send);
        toast(SHOP, "Order cancelled");
        assertEquals("", heard(look(A, SHOP)));
        assertEquals(message(SHOP, "Order cancelled"), heard(look(B, null)));
    }

    @Test
    public void nothingIsKeptThatNobodyWaitsFor() {
        toast(MAIL, "Before any call");
        look(A, null);
        toast(MAIL, "After a look, which does nothing");
        assertEquals("", heard(look(A, null)));

        press(A, MAIL);
        later(29_000);
        toast(MAIL, "Late");
        later(2_000);
        toast(MAIL, "Too late to be of that press");
        assertEquals(message(MAIL, "Late"), heard(look(A, MAIL)));

        press(A, MAIL);
        toast(MAIL, "Old");
        later(61_000);
        shadowOf(Looper.getMainLooper()).idle();
        List<?> kept = ReflectionHelpers.getStaticField(ToastLog.class, "toasts");
        assertTrue("gone from memory by itself", kept.isEmpty());
        assertEquals("", heard(look(A, MAIL)));

        ToastLog.begin(A, null, true);
        later(6 * 60_000);
        toast(MAIL, "Nobody is there any more");
        assertTrue("a call that never ended", kept.isEmpty());

        press(A, MAIL);
        for (int i = 0; i < 12; i++) toast(MAIL, "Message " + i);
        assertEquals(8, kept.size());
        assertEquals(8, look(A, MAIL).optJSONArray("messages").length());
    }

    @Test
    public void protectedAppsAndDroidPodSayNothing() throws Exception {
        TestApp.allow(true, true, true, true);
        PhoneAccessibilityService.instance = a.service;
        NotificationBridgeService.instance.onNotificationPosted(new StatusBarNotification(BANK, BANK, 1, null, 10101, 1, 0,
                new Notification.Builder(TestApp.app(), "c").setContentTitle("Code").setContentText("Your code is 481 223").build(),
                UserHandle.getUserHandleForUid(Process.myUid()), 1L));
        whenPressed = () -> {
            toast(BANK, "Copied to clipboard");
            toast(BridgeService.PACKAGE, "Paused with the volume keys");
            toast("com.android.systemui", "Your code is 481 223");
        };
        assertEquals("", heard(call(A, "click", "{\"text\":\"Send\",\"settle\":\"none\"}")));

        // Protected by the owner after it came.
        whenPressed = () -> toast(MAIL, "Mail sent");
        press(A, SHOP);
        toast(SHOP, "Order placed");
        Prefs.saveSensitiveApps(TestApp.app(), Prefs.sensitiveApps(TestApp.app()).protect(SHOP));
        Prefs.saveSensitiveApps(TestApp.app(), Prefs.sensitiveApps(TestApp.app()).unprotect(SHOP));
        assertEquals("forgotten with the change", "", heard(look(A, SHOP)));

        Prefs.setSensitiveGuard(TestApp.app(), false);
        call(A, "click", "{\"text\":\"Send\",\"settle\":\"none\"}");
        toast("com.example.bankhelper", "Transfer done");
        List<?> kept = ReflectionHelpers.getStaticField(ToastLog.class, "toasts");
        assertEquals(1, kept.size());
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, "com.example.bankhelper").commit();
        Prefs.setSensitiveGuard(TestApp.app(), true);
        assertEquals("asked again when it is told", "", heard(look(A, null)));

        // A protected app beside it: whose message it is cannot be told.
        call(A, "click", "{\"text\":\"Send\",\"settle\":\"none\"}");
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, BANK).commit();
        show(MAIL, BANK);
        toast("android", "Password saved");
        show(MAIL, SHOP);
        assertEquals("", heard(look(A, null)));
    }

    private String pixels() {
        try {
            a.service.guardPixels();
            return "";
        } catch (BridgeException e) {
            return e.code;
        }
    }

    @Test
    public void noPictureWhileAProtectedAppsMessageCanBeSeen() {
        toast(MAIL, "Mail sent");
        toast(BridgeService.PACKAGE, "Paused");
        assertEquals("messages of other apps, and DroidPod's own", "", pixels());

        // Nobody watches: ToastLog keeps nothing of it.
        toast(BANK, "Your code is 482913");
        assertEquals("blocked_notification", pixels());
        ToastLog.clear();
        assertEquals("still on screen after a pause or a revoke", "blocked_notification", pixels());
        later(3800);
        assertEquals("a long one takes that long to go", "blocked_notification", pixels());
        later(1000);
        assertEquals("", pixels());

        toast("com.example.notes", "Note saved");
        Prefs.saveSensitiveApps(TestApp.app(), Prefs.sensitiveApps(TestApp.app()).protect("com.example.notes"));
        assertEquals("protected while it is up", "blocked_notification", pixels());
        Prefs.setSensitiveGuard(TestApp.app(), false);
        assertEquals("", pixels());
    }

    @Test
    public void noPictureWhileAMessageQuotesAProtectedNotification() {
        Set<String> hidden = new HashSet<>();
        GuardText.add(hidden, "Your code is 482913");
        ReflectionHelpers.setStaticField(NotificationBridgeService.class, "protectedTexts", GuardText.freeze(hidden));
        toast(MAIL, "Copied: Your code is 482913");
        assertEquals("blocked_notification", pixels());
        later(4800);
        assertEquals("", pixels());
    }

    @Test
    public void aMessageMayNameAnotherDroidPod() throws Exception {
        TestApp.allow(true, true, true, true);
        PhoneAccessibilityService.instance = a.service;
        ShadeRowsTest.anotherDroidPod();
        press(A, MAIL);
        toast(MAIL, "Link to DroidPod copied");
        assertEquals("", pixels());
        assertEquals(message(MAIL, "Link to DroidPod copied"), heard(look(A, MAIL)));
        toast(BridgeService.PACKAGE + ".fold6", "Paused with the volume keys");
        assertEquals("its own still count", "blocked_notification", pixels());
    }

    @Test
    public void refusalsCarryNoMessage() {
        press(A, MAIL);
        toast(MAIL, "Mail sent");
        show(MAIL, BANK);
        JSONObject out = look(A, null);
        assertEquals("", heard(out));
        show(MAIL, SHOP);
        assertEquals("it is still there for the next look", message(MAIL, "Mail sent"), heard(look(A, MAIL)));
    }

    @Test
    public void pauseRevokeAndScreenOffForgetEverything() throws Exception {
        BridgeService service = new Bridge(new Transcript()).service;
        ReflectionHelpers.callInstanceMethod(service, "registerPowerReceivers");
        Runnable[] ends = {
            () -> { BridgeService.setPaused(TestApp.app(), true); BridgeService.setPaused(TestApp.app(), false); },
            () -> revoke(true),
            () -> revoke(false),
            () -> {
                TestApp.app().sendBroadcast(new Intent(Intent.ACTION_SCREEN_OFF));
                shadowOf(Looper.getMainLooper()).idle();
            },
        };
        List<?> kept = ReflectionHelpers.getStaticField(ToastLog.class, "toasts");
        for (int i = 0; i < ends.length; i++) {
            press(A, MAIL);
            toast(MAIL, "Your code is 481 223");
            assertFalse(kept.isEmpty());
            ends[i].run();
            assertTrue("case " + i, kept.isEmpty());
            toast(MAIL, "Your code is 990 114");
            assertTrue("nobody waits any more, case " + i, kept.isEmpty());
        }
    }

    /** With no tsfunnel to answer, as when it cannot be reached: the owner's wish still counts here. */
    private static void revoke(boolean all) {
        try {
            if (all) ControlClient.revokeAll(TestApp.app());
            else ControlClient.revokeClient(TestApp.app(), A);
        } catch (Exception expected) {
            return;
        }
        fail("tsfunnel answered");
    }

    /** With a delay Android drops a toast's event for that of a notification right after it. */
    @Test public void everyEventArrives() throws Exception {
        android.content.res.XmlResourceParser x = TestApp.app().getResources().getXml(R.xml.accessibility_service_config);
        while (x.next() != org.xmlpull.v1.XmlPullParser.START_TAG) { }
        assertEquals("accessibility-service", x.getName());
        assertEquals(0, x.getAttributeIntValue("http://schemas.android.com/apk/res/android", "notificationTimeout", 0));
    }
}
