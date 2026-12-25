package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.KeyguardManager;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Build;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Base64;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.time.Duration;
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
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.RealObject;
import org.robolectric.shadows.ShadowAccessibilityNodeInfo;
import org.robolectric.shadows.ShadowKeyguardManager;
import org.robolectric.shadows.ShadowPowerManager;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.util.ReflectionHelpers;

/** What the owner's pause and the guard keep, whichever call is under way and whichever way it takes to the screen. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class OwnerProtectionTest {
    private static final String MAIL = "com.example.mail", BANK = "com.example.bank";
    private static final int PAPER = 0xFFAABBCC;

    /** Runs then at the given look at the windows, and hands out a frame of one colour with text in it. */
    public static final class Phone extends PhoneAccessibilityService {
        volatile int looks = -1;
        volatile Runnable then;
        volatile Runnable onFrame;
        volatile String says = "Jane 42";
        final AtomicInteger frames = new AtomicInteger();

        @Override public List<AccessibilityWindowInfo> getWindows() {
            if (looks > 0 && --looks == 0) then.run();
            return super.getWindows();
        }

        private Bitmap frame(boolean mutable) {
            Bitmap b = Bitmap.createBitmap(320, 470, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(b);
            c.drawColor(PAPER);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(Color.BLACK);
            p.setTextSize(28);
            c.drawText(says, 20, 228, p);
            frames.incrementAndGet();
            if (onFrame != null) onFrame.run();
            return mutable ? b : b.copy(Bitmap.Config.ARGB_8888, false);
        }

        @Override Bitmap captureSoftwareFrame() {
            return frame(false);
        }

        @Override Bitmap screenshotBitmap(ScreenshotResult screenshot, Screenshot shot) {
            android.hardware.HardwareBuffer hb = screenshot.getHardwareBuffer();
            if (hb != null) hb.close();
            return frame(shot.drawOnSource());
        }
    }

    private A11y a;
    private Phone phone;
    private RpcDispatcher rpc;
    private Thread clock;

    @Before public void live() {
        TestApp.reset();
        A11y.reset();
        TestApp.prefs().edit().putBoolean(Prefs.KEY_SETUP_COMPLETED, true).putString(Prefs.KEY_GUARD_APPS, BANK).commit();
        a = new A11y(Phone.class);
        phone = (Phone) a.service;
        PhoneAccessibilityService.instance = phone;
        rpc = new RpcDispatcher(phone);
        // Robolectric's clock stands still, and a wait needs one that runs.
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

    @After public void stopClock() throws Exception {
        clock.interrupt();
        clock.join();
        LegacyScreenCapture.setBackendForTest(null);
    }

    private JSONObject call(String action, String args) throws Exception {
        return rpc.dispatch(action, new JSONObject(args), SystemClock.uptimeMillis() + 9000, "agent", 0);
    }

    private static Node mail(String text) {
        return Node.of(MAIL, "android.widget.FrameLayout", 0, 0, 320, 470)
                .add(Node.of(MAIL, "android.widget.TextView", 10, 100, 300, 140).text(text));
    }

    // ---- A pause

    private void pauseAtLook(int n, boolean resume) {
        phone.then = () -> {
            InputPauseGuard.setPaused(TestApp.app(), true);
            if (resume) InputPauseGuard.setPaused(TestApp.app(), false);
            a.clear().app("Mail", mail("Private after pause"));
        };
        phone.looks = n;
    }

    private static void assertPaused(JSONObject r, String outcome) {
        assertEquals(r.toString(), "paused", r.optString("error_code"));
        assertEquals(r.toString(), outcome, r.optString("outcome"));
        assertFalse(r.toString(), r.toString().contains("Inbox") || r.toString().contains("Private"));
        assertFalse(r.toString(), r.has("screen") || r.has("match") || r.has("matches") || r.has("windows"));
    }

    @Test public void nothingReadLeavesThePhoneAfterAPause() throws Exception {
        String[][] reads = {
                {"wait", "{\"text\":\"Delivered\",\"timeout_ms\":2500}"}, {"get_tree", "{}"}, {"find", "{\"text\":\"n\"}"},
                {"wait", "{\"text\":\"Inbox\"}"}, {"get_pixels", "{\"points\":[{\"x\":1,\"y\":1}]}"}};
        for (String[] read : reads) {
            TestApp.prefs().edit().putBoolean(Prefs.KEY_PAUSED, false).commit();
            a.clear().app("Mail", mail("Inbox"));
            pauseAtLook(2, false);
            assertPaused(call(read[0], read[1]), "not_sent");
            assertTrue(read[0] + " looked", phone.looks == 0);
        }
    }

    @Test public void aWaitEndsWithThePause() throws Exception {
        a.app("Mail", mail("Inbox"));
        pauseAtLook(12, false);
        long start = SystemClock.uptimeMillis();
        assertPaused(call("wait", "{\"text\":\"Delivered\",\"timeout_ms\":8000}"), "not_sent");
        assertTrue("not at its own end", SystemClock.uptimeMillis() - start < 7000);
    }

    @Test public void whatBecameOfAnInputStaysAfterAPause() throws Exception {
        for (boolean resumed : new boolean[] {false, true}) {
            TestApp.prefs().edit().putBoolean(Prefs.KEY_PAUSED, false).commit();
            Node send = Node.of(MAIL, "android.widget.Button", 20, 200, 200, 260).click().text("Send");
            AtomicInteger clicks = new AtomicInteger();
            shadowOf(send.info).setOnPerformActionListener((action, args) -> {
                clicks.incrementAndGet();
                InputPauseGuard.setPaused(TestApp.app(), true);
                if (resumed) InputPauseGuard.setPaused(TestApp.app(), false);
                return true;
            });
            a.clear().app("Mail", mail("Inbox").add(send));
            assertPaused(call("click", "{\"text\":\"Send\"}"), "sent");
            assertEquals(1, clicks.get());
        }
    }

    @Test public void aRefusedInputBringsNoScreenAfterAPause() throws Exception {
        a.app("Mail", mail("Inbox"));
        pauseAtLook(4, true);
        assertPaused(call("click", "{\"text\":\"Not there\"}"), "not_sent");
    }

    // ---- Global actions

    private int performed() {
        return shadowOf(phone).getGlobalActionsPerformed().size();
    }

    private JSONObject global(String action) throws Exception {
        return call("global_action", "{\"action\":\"" + action + "\",\"settle\":\"none\"}");
    }

    @Test public void globalActionsDoNotReachAProtectedApp() throws Exception {
        a.app("Bank", Node.of(BANK, "android.widget.FrameLayout", 0, 0, 320, 470));
        for (String action : new String[] {"back", "recents", "notifications", "quick_settings"}) {
            JSONObject r = global(action);
            assertEquals(action, "blocked_app", r.optString("error_code"));
            assertEquals(action, "not_sent", r.optString("outcome"));
        }
        assertEquals(0, performed());
        assertEquals("the ways out stay", "sent", global("home").optString("outcome"));
        assertEquals("sent", global("dismiss_notifications").optString("outcome"));
        assertEquals(2, performed());

        // DroidPod's own screen may be left, though not operated.
        a.clear().app("DroidPod", Node.of(BridgeService.PACKAGE, "android.widget.FrameLayout", 0, 0, 320, 470));
        assertEquals("sent", global("back").optString("outcome"));
    }

    @Test public void globalActionsDoNotReachTheLockScreen() throws Exception {
        a.app("Mail", mail("Inbox"));
        ShadowKeyguardManager keyguard = shadowOf(TestApp.app().getSystemService(KeyguardManager.class));
        keyguard.setKeyguardLocked(true);
        keyguard.setIsDeviceLocked(true);
        keyguard.setIsDeviceSecure(true);
        for (String action : new String[] {"back", "recents", "notifications", "quick_settings"}) {
            JSONObject r = global(action);
            assertEquals(action, "device_locked", r.optString("error_code"));
        }
        assertEquals(0, performed());
    }

    // ---- DroidPod's own pages in a browser

    private static Node browser(String pkg, String field, String address, String page) {
        return Node.of(pkg, "android.widget.FrameLayout", 0, 0, 320, 470)
                .add(Node.of(pkg, "android.widget.EditText", 0, 0, 320, 40).id(pkg + ":id/" + field).edit().text(address))
                .add(Node.of(pkg, "android.widget.Button", 20, 200, 200, 260).click().text(page));
    }

    /** Robolectric does not look views up by id. */
    @Implements(AccessibilityNodeInfo.class)
    public static class FindById extends ShadowAccessibilityNodeInfo {
        @RealObject AccessibilityNodeInfo node;

        @Implementation protected List<AccessibilityNodeInfo> findAccessibilityNodeInfosByViewId(String id) {
            List<AccessibilityNodeInfo> found = new ArrayList<>();
            if (id.equals(node.getViewIdResourceName())) found.add(node);
            for (int i = 0; i < node.getChildCount(); i++) found.addAll(node.getChild(i).findAccessibilityNodeInfosByViewId(id));
            return found;
        }
    }

    @Test @Config(shadows = FindById.class) public void anAgentDoesNotOperateDroidPodsPagesInABrowser() throws Exception {
        BridgeState.update(bs -> bs.mcpUrl = "https://droidpod.tail1.ts.net/mcp");
        for (String[] b : new String[][] {{"com.android.chrome", "url_bar", "droidpod.tail1.ts.net/approve/ab12"},
                {"com.sec.android.app.sbrowser", "location_bar_edit_text", "\u200edroidpod.tail1.ts.net"},
                {"org.mozilla.firefox", "mozac_browser_toolbar_url_view", "https://droidpod-fold6.tail1.ts.net/approve/ab12"}}) {
            a.clear().app("Browser", browser(b[0], b[1], b[2], "Approve"));
            for (String[] input : new String[][] {{"click", "{\"text\":\"Approve\"}"}, {"key", "{\"key\":\"enter\"}"}, {"screenshot", "{}"}}) {
                JSONObject r = call(input[0], input[1]);
                assertEquals(r.toString(), "protected_ui", r.optString("error_code"));
            }
            assertEquals("the way out", "sent", global("back").optString("outcome"));
        }
        // Another address, and a page or a chat that only names this one.
        for (Node other : new Node[] {browser("com.android.chrome", "url_bar", "example.com/?q=droidpod.tail1.ts.net", "Approve"),
                browser("com.android.chrome", "url_bar", "what is droidpod.tail1.ts.net", "https://droidpod.tail1.ts.net/mcp"),
                browser(MAIL, "link_url", "https://droidpod.tail1.ts.net/mcp", "Send")}) {
            a.clear().app("Other", other);
            phone.guardScreen(true);
        }
        BridgeState.update(bs -> bs.mcpUrl = "");
        a.clear().app("Browser", browser("com.android.chrome", "url_bar", "", "Approve"));
        phone.guardScreen(true);
    }

    /** A picture taken of an own page would go out if the owner left the page before the last check: none is taken. */
    @Test @Config(sdk = 34, shadows = FindById.class) public void noPictureIsTakenOfAnOwnPage() throws Exception {
        BridgeState.update(bs -> bs.mcpUrl = "https://droidpod.tail1.ts.net/mcp");
        phone.says = "Code 483 920";
        String[][] calls = {{"screenshot", "{}"}, {"get_pixels", "{\"points\":[{\"x\":1,\"y\":1}]}"}, {"ocr", "{}"}};
        for (String[] c : calls) {
            for (int i = 0; i < 4; i++) {
                a.clear();
                if (i < 2) a.app("Browser", browser("com.android.chrome", "url_bar", "droidpod.tail1.ts.net/approve/ab12", "Approve"));
                else a.app("DroidPod", Node.of(BridgeService.PACKAGE, "android.widget.FrameLayout", 0, 0, 320, 470));
                phone.onFrame = i % 2 == 0 ? null : () -> a.clear().app("Mail", mail("Inbox"));
                phone.frames.set(0);
                JSONObject r = call(c[0], c[1]);
                assertEquals(c[0] + i + ": " + r, "protected_ui", r.optString("error_code"));
                assertEquals(c[0] + i, 0, phone.frames.get());
            }
            // Another app's page is read as before.
            phone.onFrame = null;
            a.clear().app("Mail", mail("Inbox"));
            JSONObject r = call(c[0], c[1]);
            assertFalse(c[0] + ": " + r, r.has("error_code"));
            assertTrue(c[0], phone.frames.get() > 0);
        }
    }

    // ---- The small bar of a protected app over another app

    private AccessibilityWindowInfo barOverMail(String pkg) {
        a.clear();
        AccessibilityWindowInfo bar = a.window(AccessibilityWindowInfo.TYPE_SYSTEM, "Call", new Rect(0, 200, 320, 236),
                Node.of(pkg, "android.widget.LinearLayout", 0, 200, 320, 236).desc("Jane Doe")
                        .add(Node.of(pkg, "android.widget.TextView", 0, 200, 320, 236).text("Jane 42")));
        a.app("Mail", mail("Inbox"));
        return bar;
    }

    /** The colours in and beside the bar, in each of the ways to a picture. */
    private void assertPictures(boolean modern, boolean black) throws Exception {
        JSONObject shot = call("screenshot", "{\"max_width\":320,\"quality\":95}");
        assertEquals(shot.toString(), 320, shot.optInt("image_width"));
        byte[] jpeg = Base64.decode(shot.getString("base64"), Base64.DEFAULT);
        Bitmap image = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
        assertEquals("beside the bar", 0xAA, Color.red(image.getPixel(300, 180)), 6);
        assertEquals("in the bar", black ? 0 : 0xAA, Color.red(image.getPixel(300, 218)), 6);
        if (!modern) return;
        JSONObject px = call("get_pixels", "{\"points\":[{\"x\":300,\"y\":199},{\"x\":300,\"y\":200},{\"x\":300,\"y\":235},{\"x\":300,\"y\":236}]}");
        String[] want = {"#AABBCC", black ? "#000000" : "#AABBCC", black ? "#000000" : "#AABBCC", "#AABBCC"};
        for (int i = 0; i < want.length; i++) {
            assertEquals(px.toString(), want[i], px.getJSONArray("colors").getJSONObject(i).getString("hex").toUpperCase());
        }
        JSONObject ocr = call("ocr", "{}");
        assertEquals(ocr.toString(), !black, ocr.getString("text").contains("42"));
    }

    @Test @Config(sdk = 34) public void aProtectedAppsBarIsBlackInEveryPicture() throws Exception {
        barOverMail(BANK);
        assertPictures(true, true);
        barOverMail("com.example.notes");
        assertPictures(true, false);
    }

    @Test @Config(sdk = 29) public void aProtectedAppsBarIsBlackOnOldAndroidToo() throws Exception {
        LegacyScreenCapture.setBackendForTest(ctx -> phone.frame(false));
        barOverMail(BANK);
        assertPictures(false, true);
        barOverMail("com.example.notes");
        assertPictures(false, false);
    }

    /** A dark display gives a black picture, or the always-on display: neither is an answer. */
    @Test @Config(sdk = {29, 34}) public void aDarkScreenGivesNoPicture() throws Exception {
        LegacyScreenCapture.setBackendForTest(ctx -> phone.frame(false));
        ShadowPowerManager power = shadowOf(TestApp.app().getSystemService(PowerManager.class));
        a.app("Mail", mail("Inbox"));
        List<String[]> pictures = new ArrayList<>();
        pictures.add(new String[] {"screenshot", "{}"});
        if (Build.VERSION.SDK_INT >= 30) {
            pictures.add(new String[] {"get_pixels", "{\"points\":[{\"x\":1,\"y\":1}]}"});
            pictures.add(new String[] {"ocr", "{}"});
        }
        for (String[] p : pictures) {
            phone.onFrame = null;
            power.setIsInteractive(true);
            JSONObject lit = call(p[0], p[1]);
            assertFalse(p[0] + ": " + lit, lit.has("error_code"));
            // Off already, and going off while the picture is taken.
            for (boolean before : new boolean[] {true, false}) {
                power.setIsInteractive(!before);
                phone.onFrame = () -> power.setIsInteractive(false);
                JSONObject r = call(p[0], p[1]);
                String what = p[0] + ", off before " + before + ": " + r;
                assertEquals(what, "screen_off", r.optString("error_code"));
                for (String key : new String[] {"base64", "file_id", "colors", "text", "blocks"}) assertFalse(what, r.has(key));
            }
        }
    }

    /** The phone counts as on before anything is on its display, and that fades in: a picture from then is black or dim. */
    @Test @Config(sdk = {29, 34}) public void aPictureWaitsUntilTheScreenIsThere() throws Exception {
        LegacyScreenCapture.setBackendForTest(ctx -> phone.frame(false));
        ShadowPowerManager power = shadowOf(TestApp.app().getSystemService(PowerManager.class));
        BridgeService bridge = TestApp.service();
        ReflectionHelpers.callInstanceMethod(bridge, "registerPowerReceivers");
        long[] frame = new long[1];
        phone.onFrame = () -> frame[0] = SystemClock.uptimeMillis();
        try {
            a.app("Mail", mail("Inbox"));
            List<String[]> pictures = new ArrayList<>();
            pictures.add(new String[] {"screenshot", "{}"});
            if (Build.VERSION.SDK_INT >= 30) {
                pictures.add(new String[] {"get_pixels", "{\"points\":[{\"x\":1,\"y\":1}]}"});
                pictures.add(new String[] {"ocr", "{}"});
            }
            for (String[] p : pictures) {
                // Android's report that the screen came on can be there before the call, or after it.
                for (boolean told : new boolean[] {true, false}) {
                    String what = p[0] + ", told " + told;
                    power.setIsInteractive(false);
                    bridge.sendBroadcast(new Intent(Intent.ACTION_SCREEN_OFF));
                    shadowOf(Looper.getMainLooper()).idle();
                    assertEquals(what, "screen_off", call(p[0], p[1]).optString("error_code"));
                    power.setIsInteractive(true);
                    long on = SystemClock.uptimeMillis();
                    if (told) bridge.sendBroadcast(new Intent(Intent.ACTION_SCREEN_ON));
                    shadowOf(Looper.getMainLooper()).idle();
                    assertFalse(what, call(p[0], p[1]).has("error_code"));
                    long after = frame[0] - on;
                    assertTrue(what + ": " + after + " ms", after > PhoneAccessibilityService.COMES_ON_MS * 3 / 4 && after < 3000);
                    if (!told) bridge.sendBroadcast(new Intent(Intent.ACTION_SCREEN_ON));
                    shadowOf(Looper.getMainLooper()).idle();
                    long next = SystemClock.uptimeMillis();
                    assertFalse(what, call(p[0], p[1]).has("error_code"));
                    assertTrue(what + ", the next one: " + (frame[0] - next) + " ms", frame[0] - next < 700);
                }
            }
        } finally {
            bridge.unregisterReceiver(ReflectionHelpers.getField(bridge, "powerReceiver"));
        }
    }

    /** The pictures go when the screen does, long before the five minutes are over: whoever comes for one is told why. */
    @Test @Config(sdk = 34) public void aPictureThatWentWithTheScreenSaysSo() throws Exception {
        ShadowPowerManager power = shadowOf(TestApp.app().getSystemService(PowerManager.class));
        BridgeService bridge = TestApp.service();
        ReflectionHelpers.callInstanceMethod(bridge, "registerPowerReceivers");
        try {
            a.app("Mail", mail("Inbox"));
            String id = call("screenshot", "{}").getString("file_id");
            for (String screen : new String[] {Intent.ACTION_SCREEN_OFF, Intent.ACTION_SCREEN_ON}) {
                power.setIsInteractive(screen.equals(Intent.ACTION_SCREEN_ON));
                bridge.sendBroadcast(new Intent(screen));
                shadowOf(Looper.getMainLooper()).idle();
            }
            JSONObject r = call("files", "{\"action\":\"copy\",\"source\":\"" + id + "\",\"destination\":\"gallery\"}");
            assertEquals(r.toString(), "file_id_not_found", r.optString("error_code"));
            assertTrue(r.toString(), r.getString("hint").contains("screen goes dark"));
        } finally {
            bridge.unregisterReceiver(ReflectionHelpers.getField(bridge, "powerReceiver"));
        }
    }

    @Test @Config(sdk = 34) public void aBarThatMovedDuringTheCaptureSpoilsThePicture() throws Exception {
        for (String[] picture : new String[][] {{"screenshot", "{}"}, {"get_pixels", "{\"points\":[{\"x\":1,\"y\":1}]}"}, {"ocr", "{}"}}) {
            AccessibilityWindowInfo bar = barOverMail(BANK);
            phone.onFrame = () -> shadowOf(bar).setBoundsInScreen(new Rect(0, 260, 320, 296));
            JSONObject r = call(picture[0], picture[1]);
            assertEquals(r.toString(), "screenshot_failed", r.optString("error_code"));
        }
    }

    @Test public void aProtectedAppsBarIsNeitherTouchedNorRead() throws Exception {
        for (String pkg : new String[] {BANK, "com.example.notes"}) {
            int id = barOverMail(pkg).getId();
            boolean guarded = BANK.equals(pkg);
            JSONObject screen = call("get_tree", "{}");
            assertTrue("the rest of the screen stays usable", screen.toString().contains("Inbox"));
            assertFalse(screen.toString(), guarded && screen.toString().contains("Jane"));
            for (String window : new String[] {"{\"package\":\"" + pkg + "\"}", String.valueOf(id)}) {
                JSONObject named = call("get_tree", "{\"window\":" + window + "}");
                assertEquals(named.toString(), guarded ? "blocked_app" : "", named.optString("error_code"));
                assertNotEquals(named.toString(), guarded, named.toString().contains("Jane"));
            }
            String touched = "";
            try {
                ReflectionHelpers.callInstanceMethod(phone, "rejectIfCovered", ReflectionHelpers.ClassParameter.from(int.class, 100),
                        ReflectionHelpers.ClassParameter.from(int.class, 215), ReflectionHelpers.ClassParameter.from(int.class, -1),
                        ReflectionHelpers.ClassParameter.from(boolean.class, false));
            } catch (Exception e) {
                Throwable t = e;
                while (t.getCause() != null) t = t.getCause();
                touched = ((BridgeException) t).code;
            }
            assertEquals(guarded ? "blocked_app" : "", touched);
        }
        barOverMail(BANK);
        JSONObject click = call("click", "{\"x\":100,\"y\":215,\"settle\":\"none\"}");
        assertEquals(click.toString(), "blocked_app", click.optString("error_code"));
        assertTrue(click.toString(), click.optString("hint").contains("rest of the screen"));
        assertTrue(shadowOf(phone).getGesturesDispatched().isEmpty());
        // Off the bar the guard has nothing against a touch.
        ReflectionHelpers.callInstanceMethod(phone, "rejectIfCovered", ReflectionHelpers.ClassParameter.from(int.class, 100),
                ReflectionHelpers.ClassParameter.from(int.class, 199), ReflectionHelpers.ClassParameter.from(int.class, -1),
                ReflectionHelpers.ClassParameter.from(boolean.class, false));
    }
}
