package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityRecord;
import android.view.accessibility.AccessibilityWindowInfo;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.util.ReflectionHelpers;

/** A page is drawn on for a while after its window left the list: no picture may show it. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ClosingPagesTest {
    private static final String MAIL = "com.example.mail", BANK = "com.example.bank";
    private static final String SECRET = "Code 483 920";
    private static final String[][] PICTURES = {{"screenshot", "{}"}, {"get_pixels", "{\"points\":[{\"x\":1,\"y\":1}]}"}, {"ocr", "{}"}};

    /** Its frames show the page until it is drawn no more, whatever the windows say. */
    public static final class Phone extends PhoneAccessibilityService {
        volatile long drawnUntil;
        volatile Runnable onFrame;
        final List<Long> frames = new CopyOnWriteArrayList<>();

        private Bitmap frame(boolean mutable) {
            long at = SystemClock.uptimeMillis();
            frames.add(at);
            Bitmap b = Bitmap.createBitmap(320, 470, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(b);
            c.drawColor(Color.WHITE);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(Color.BLACK);
            p.setTextSize(28);
            c.drawText(at < drawnUntil ? SECRET : "Inbox", 20, 228, p);
            if (onFrame != null) onFrame.run();
            return mutable ? b : b.copy(Bitmap.Config.ARGB_8888, false);
        }

        @Override Bitmap captureSoftwareFrame() {
            return frame(false);
        }

        @Override Bitmap softBitmap(ScreenshotResult screenshot) {
            return screenshotBitmap(screenshot, null);
        }

        @Override Bitmap screenshotBitmap(ScreenshotResult screenshot, Screenshot shot) {
            android.hardware.HardwareBuffer hb = screenshot.getHardwareBuffer();
            if (hb != null) hb.close();
            return frame(shot != null && shot.drawOnSource());
        }
    }

    private A11y a;
    private Phone phone;
    private Thread clock;

    @Before public void live() {
        TestApp.reset();
        A11y.reset();
        TestApp.prefs().edit().putBoolean(Prefs.KEY_SETUP_COMPLETED, true).putString(Prefs.KEY_GUARD_APPS, BANK).commit();
        a = new A11y(Phone.class);
        phone = (Phone) a.service;
        PhoneAccessibilityService.instance = phone;
        // Robolectric's clock stands still, and a wait needs one that runs.
        clock = new Thread(() -> {
            try {
                while (true) {
                    Thread.sleep(5);
                    ShadowSystemClock.advanceBy(Duration.ofMillis(5));
                }
            } catch (InterruptedException ignored) {
            }
        });
        clock.start();
    }

    @After public void stopClock() throws Exception {
        clock.interrupt();
        clock.join();
    }

    private JSONObject call(String[] c) throws Exception {
        JSONObject r = new RpcDispatcher(phone).dispatch(c[0], new JSONObject(c[1]), SystemClock.uptimeMillis() + 9000, "agent", 0);
        r.remove("base64");
        return r;
    }

    private static Node page(String pkg) {
        return Node.of(pkg, "android.widget.FrameLayout", 0, 0, 320, 470)
                .add(Node.of(pkg, "android.widget.TextView", 10, 100, 300, 140).text("Page"));
    }

    private void event(int type, int changes, AccessibilityWindowInfo w, String pkg) {
        AccessibilityEvent e = AccessibilityEvent.obtain(type);
        e.setPackageName(pkg);
        ReflectionHelpers.setField(AccessibilityRecord.class, e, "mSourceWindowId", w.getId());
        ReflectionHelpers.setField(AccessibilityEvent.class, e, "mWindowChangeTypes", changes);
        assertEquals(w.getId(), e.getWindowId());
        phone.onAccessibilityEvent(e);
    }

    /** The page leaves the list now and is drawn for ms more. @return now */
    private long leave(long ms) {
        long now = SystemClock.uptimeMillis();
        phone.frames.clear();
        phone.drawnUntil = now + ms;
        a.clear().app("Mail", page(MAIL));
        return now;
    }

    private void assertClean(JSONObject r, long since) {
        assertEquals(r.toString(), "", r.optString("error_code"));
        assertFalse(r.toString(), r.optString("text").contains("483"));
        assertEquals("one frame", 1, phone.frames.size());
        assertTrue("a frame after " + (phone.frames.get(0) - since), phone.frames.get(0) >= since);
    }

    @Test public void aPictureWaitsForAProtectedAppThatALookFound() throws Exception {
        for (String[] c : PICTURES) {
            a.clear().app("Bank", page(BANK));
            assertEquals("blocked_app", call(c).optString("error_code"));
            long left = leave(720);
            assertClean(call(c), left + ClosingPages.CLOSING_MS);
            long next = SystemClock.uptimeMillis();
            assertEquals("", call(c).optString("error_code"));
            assertTrue("only once", phone.frames.get(1) - next < ClosingPages.CLOSING_MS / 2);
        }
    }

    @Test public void aPictureWaitsForAProtectedAppThatNoCallMet() throws Exception {
        for (String[] c : PICTURES) {
            a.clear();
            AccessibilityWindowInfo bank = a.app("Bank", page(BANK));
            event(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, 0, bank, BANK);
            long left = leave(720);
            event(AccessibilityEvent.TYPE_WINDOWS_CHANGED, AccessibilityEvent.WINDOWS_CHANGE_REMOVED, bank, null);
            assertClean(call(c), left + ClosingPages.CLOSING_MS);
        }
    }

    /** Android hides every app while it asks something. The app may not say again whose the window is that comes back. */
    @Test public void aPictureWaitsEachTimeAProtectedAppLeaves() throws Exception {
        AccessibilityWindowInfo bank = a.app("Bank", page(BANK));
        assertEquals("blocked_app", call(PICTURES[2]).optString("error_code"));
        for (int i = 0; i < 3; i++) {
            long left = leave(720);
            assertClean(call(PICTURES[2]), left + ClosingPages.CLOSING_MS);
            phone.frames.clear();
            long next = SystemClock.uptimeMillis();
            if (i > 0) event(AccessibilityEvent.TYPE_WINDOWS_CHANGED, AccessibilityEvent.WINDOWS_CHANGE_REMOVED, bank, null);
            assertClean(call(PICTURES[2]), next);
            assertTrue("told once", phone.frames.get(0) - next < ClosingPages.CLOSING_MS / 2);
            shadowOf(bank).setRoot(null);
            shadowOf(phone).setWindows(Collections.singletonList(bank));
            assertEquals("blocked_app", call(PICTURES[2]).optString("error_code"));
        }
    }

    /** Under Android's question about an app that hangs every app is drawn as before, and none of them is listed. */
    @Test public void aProtectedAppUnderAQuestionOfAndroidIsStillOnTheScreen() throws Exception {
        Rect at = new Rect(20, 180, 300, 300);
        for (String beside : new String[] {BANK, "com.example.notes"}) {
            a.clear();
            AccessibilityWindowInfo other = a.app("Other", page(beside));
            shadowOf(other).setActive(false);
            shadowOf(other).setFocused(false);
            a.app("Mail", page(MAIL));
            boolean bank = BANK.equals(beside);
            assertEquals(beside, bank ? "blocked_app" : "", call(PICTURES[0]).optString("error_code"));
            for (int round = 0; round < 2; round++) {
                phone.drawnUntil = Long.MAX_VALUE;
                a.clear().window(AccessibilityWindowInfo.TYPE_SYSTEM, "Mail isn't responding", at, Node.of("android", "android.widget.FrameLayout", 20, 180, 300, 300)
                        .add(Node.of("android", "android.widget.Button", 40, 200, 280, 240).text("Wait")));
                Thread.sleep(2 * ClosingPages.CLOSING_MS);
                for (String[] c : PICTURES) assertEquals(beside + round + c[0], bank ? "blocked_app" : "", call(c).optString("error_code"));
                JSONObject tree = call(new String[] {"get_tree", "{}"});
                assertEquals(beside + round + tree, bank, "blocked_app".equals(tree.optString("error_code")));
                // The answer closes it, and the next question finds another app there.
                long left = leave(720);
                assertClean(call(PICTURES[0]), left + (bank ? ClosingPages.CLOSING_MS : 0));
                bank = false;
            }
        }
    }

    /** A sheet of pkg's at the bottom of the screen is the only window listed. */
    private void sheet(String pkg) {
        AccessibilityWindowInfo w = a.clear().window(AccessibilityWindowInfo.TYPE_APPLICATION, "Sheet", new Rect(0, 240, 320, 470),
                Node.of(pkg, "android.widget.FrameLayout", 0, 240, 320, 470).add(Node.of(pkg, "android.widget.Button", 40, 400, 280, 440).text("Share")));
        shadowOf(w).setActive(true);
        shadowOf(w).setFocused(true);
    }

    private void refusesAll(String why, boolean refused) throws Exception {
        for (String[] c : PICTURES) assertEquals(why + c[0], refused ? "blocked_app" : "", call(c).optString("error_code"));
        JSONObject tree = call(new String[] {"get_tree", "{}"});
        assertEquals(why + tree, refused, "blocked_app".equals(tree.optString("error_code")));
    }

    /** The app shows through around such a sheet, which is the only one listed: a call met the app before, or only its own event told of it. */
    @Test public void aProtectedAppUnderASheetOfAndroidIsStillOnTheScreen() throws Exception {
        for (String asks : new String[] {"com.android.intentresolver", "android", "com.google.android.permissioncontroller"}) {
            for (boolean met : new boolean[] {true, false}) {
                String why = asks + met + " ";
                a.clear().app("Mail", page(MAIL));
                refusesAll(why, false);
                a.clear();
                AccessibilityWindowInfo bank = a.app("Bank", page(BANK));
                event(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, 0, bank, BANK);
                if (met) refusesAll(why, true);
                phone.drawnUntil = Long.MAX_VALUE;
                sheet(asks);
                refusesAll(why, true);
                Thread.sleep(2 * ClosingPages.CLOSING_MS);
                refusesAll(why, true);
                // Nor does the shade over both of them make a difference.
                AccessibilityWindowInfo shade = a.clear().window(AccessibilityWindowInfo.TYPE_SYSTEM, "Shade", new Rect(0, 0, 320, 470),
                        Node.of(PhoneAccessibilityService.SYSTEM_UI, "android.widget.FrameLayout", 0, 0, 320, 470));
                event(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, 0, shade, PhoneAccessibilityService.SYSTEM_UI);
                refusesAll(why, true);
                // Another app takes the answer, and what was below goes with the sheet.
                long left = leave(720);
                assertClean(call(PICTURES[0]), left + ClosingPages.CLOSING_MS);
                refusesAll(why, false);
                sheet(asks);
                refusesAll(why, false);
            }
        }
    }

    /** Nobody looked when the protected app, which was only beside the one in front, went away: the sheet that comes later is over that one alone. */
    @Test public void aProtectedAppThatWasOnlyBesideAnotherIsNotUnderALaterSheet() throws Exception {
        AccessibilityWindowInfo bank = split();
        refusesAll("beside ", true);
        leave(0);
        event(AccessibilityEvent.TYPE_WINDOWS_CHANGED, AccessibilityEvent.WINDOWS_CHANGE_REMOVED, bank, null);
        Thread.sleep(2 * ClosingPages.CLOSING_MS);
        sheet("com.android.intentresolver");
        refusesAll("later ", false);
    }

    /** Two apps in two halves, of which the one that is not protected has the focus. */
    private AccessibilityWindowInfo split() {
        AccessibilityWindowInfo mail = a.clear().app("Mail", page(MAIL));
        AccessibilityWindowInfo bank = a.app("Bank", page(BANK));
        shadowOf(bank).setActive(false);
        shadowOf(bank).setFocused(false);
        shadowOf(mail).setActive(true);
        shadowOf(mail).setFocused(true);
        return bank;
    }

    /** A sheet that opens shows nothing for a moment. A look at that time does not make the app under it one that has left. */
    @Test public void aSheetThatShowsNothingYetIsNoOtherApp() throws Exception {
        AccessibilityWindowInfo bank = split();
        refusesAll("beside ", true);
        phone.drawnUntil = Long.MAX_VALUE;
        AccessibilityWindowInfo sheet = a.clear().window(AccessibilityWindowInfo.TYPE_APPLICATION, "Share", new Rect(0, 0, 320, 470), null);
        event(AccessibilityEvent.TYPE_WINDOWS_CHANGED, AccessibilityEvent.WINDOWS_CHANGE_REMOVED, bank, null);
        event(AccessibilityEvent.TYPE_WINDOWS_CHANGED, AccessibilityEvent.WINDOWS_CHANGE_ADDED, sheet, null);
        call(new String[] {"status", "{}"});
        sheet("android");
        Thread.sleep(2 * ClosingPages.CLOSING_MS);
        refusesAll("under the sheet ", true);
    }

    /** The sheet lies over the protected app in its half, and the app in the other half has the focus. */
    @Test public void aSheetInTheHalfWithoutTheFocusCountsToo() throws Exception {
        split();
        refusesAll("beside ", true);
        phone.drawnUntil = Long.MAX_VALUE;
        sheet("com.android.intentresolver");
        refusesAll("sheet in front ", true);
        AccessibilityWindowInfo mail = a.app("Mail", page(MAIL));
        for (AccessibilityWindowInfo w : phone.getWindows()) {
            shadowOf(w).setActive(w.getId() == mail.getId());
            shadowOf(w).setFocused(w.getId() == mail.getId());
        }
        Thread.sleep(2 * ClosingPages.CLOSING_MS);
        refusesAll("mail in front ", true);
    }

    /** What Android says of a window now counts more than what is remembered of it. */
    @Test public void anEventOfAProtectedAppNamesItsWindow() throws Exception {
        AccessibilityWindowInfo w = a.app("App", page(MAIL));
        assertEquals("", call(PICTURES[2]).optString("error_code"));
        leave(0);
        assertEquals("", call(PICTURES[2]).optString("error_code"));
        event(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, 0, w, BANK);
        shadowOf(phone).setWindows(Collections.singletonList(w));
        assertEquals("blocked_app", call(PICTURES[2]).optString("error_code"));
    }

    @Test public void whatClosedLongAgoIsNotWaitedFor() throws Exception {
        AccessibilityWindowInfo bank = a.app("Bank", page(BANK));
        assertEquals("blocked_app", call(PICTURES[0]).optString("error_code"));
        leave(720);
        event(AccessibilityEvent.TYPE_WINDOWS_CHANGED, AccessibilityEvent.WINDOWS_CHANGE_REMOVED, bank, null);
        ShadowSystemClock.advanceBy(Duration.ofMillis(ClosingPages.CLOSING_MS));
        long asked = SystemClock.uptimeMillis();
        assertClean(call(PICTURES[0]), asked);
        assertTrue(phone.frames.get(0) - asked < ClosingPages.CLOSING_MS / 2);
    }

    @Test public void anOrdinaryAppIsNotWaitedFor() throws Exception {
        for (boolean guard : new boolean[] {true, false}) {
            TestApp.prefs().edit().putBoolean(Prefs.KEY_SENSITIVE_GUARD, guard).commit();
            a.clear().app("App", page(guard ? "com.example.notes" : BANK));
            assertEquals("", call(PICTURES[0]).optString("error_code"));
            ShadowSystemClock.advanceBy(Duration.ofMillis(400)); // the pause between two pictures
            long left = leave(0);
            assertClean(call(PICTURES[0]), left);
            assertTrue("after " + (phone.frames.get(0) - left), phone.frames.get(0) - left < ClosingPages.CLOSING_MS / 2);
        }
    }

    @Test public void aProtectedAppOnAnotherDisplayIsNotWaitedFor() throws Exception {
        a.app("Mail", page(MAIL));
        assertEquals("", call(PICTURES[0]).optString("error_code"));
        // Its window is not among those of the phone's own display, so no look finds it.
        AccessibilityEvent e = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED);
        e.setPackageName(BANK);
        ReflectionHelpers.setField(AccessibilityRecord.class, e, "mSourceWindowId", 77);
        ReflectionHelpers.setField(AccessibilityRecord.class, e, "mSourceDisplayId", 2);
        phone.onAccessibilityEvent(e);
        ShadowSystemClock.advanceBy(Duration.ofMillis(400));
        phone.frames.clear();
        long asked = SystemClock.uptimeMillis();
        assertClean(call(PICTURES[0]), asked);
        assertTrue("after " + (phone.frames.get(0) - asked), phone.frames.get(0) - asked < ClosingPages.CLOSING_MS / 2);
    }

    @Test public void slowAnimationsTakeLonger() throws Exception {
        Settings.Global.putFloat(phone.getContentResolver(), Settings.Global.TRANSITION_ANIMATION_SCALE, 2);
        a.app("Bank", page(BANK));
        assertEquals("blocked_app", call(PICTURES[2]).optString("error_code"));
        long left = leave(1440);
        assertClean(call(PICTURES[2]), left + 2 * ClosingPages.CLOSING_MS);
    }

    @Test public void aProtectedAppThatCameAndWentDuringTheFrameSpoilsIt() throws Exception {
        for (String[] c : PICTURES) {
            a.clear().app("Mail", page(MAIL));
            phone.onFrame = () -> {
                AccessibilityWindowInfo bank = a.app("Bank", page(BANK));
                event(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, 0, bank, BANK);
                a.clear().app("Mail", page(MAIL));
                event(AccessibilityEvent.TYPE_WINDOWS_CHANGED, AccessibilityEvent.WINDOWS_CHANGE_REMOVED, bank, null);
            };
            assertEquals("blocked_app", call(c).optString("error_code"));
            phone.onFrame = null;
            ShadowSystemClock.advanceBy(Duration.ofSeconds(2));
        }
    }

    // ---- DroidPod's page

    @Test public void noPictureWhileDroidPodsPageIsShownWithoutAWindow() throws Exception {
        // The recents screen is listed, and the card in it is the page itself.
        a.app("Recents", page("com.android.launcher3"));
        ActivityController<MainActivity> page = Robolectric.buildActivity(MainActivity.class).create();
        page.start();
        for (String[] c : PICTURES) {
            JSONObject r = call(c);
            assertEquals(r.toString(), "protected_ui", r.optString("error_code"));
        }
        assertEquals(0, phone.frames.size());
        assertEquals("its tree can still be read", "", call(new String[] {"get_tree", "{}"}).optString("error_code"));
        page.stop();
        assertClean(call(PICTURES[0]), 0);
    }

    @Test public void aPictureWaitsUntilDroidPodsPageStops() throws Exception {
        for (String[] c : PICTURES) {
            ClosingPages.ownPage(true);
            long left = leave(400);
            Thread stop = new Thread(() -> {
                while (SystemClock.uptimeMillis() < left + 400) Thread.yield();
                ClosingPages.ownPage(false);
            });
            stop.start();
            assertClean(call(c), left + 400);
            stop.join();
            assertTrue("no longer than it takes", phone.frames.get(0) - left < ClosingPages.CLOSING_MS);
        }
    }

    @Test public void aFrameTakenAsDroidPodsPageOpensIsRefused() throws Exception {
        a.app("Mail", page(MAIL));
        for (String[] c : PICTURES) {
            phone.onFrame = () -> ClosingPages.ownPage(true);
            assertEquals("protected_ui", call(c).optString("error_code"));
            ClosingPages.ownPage(false);
        }
    }

    @Test @Config(sdk = 34, shadows = OwnerProtectionTest.FindById.class) public void aPictureWaitsForDroidPodsPageInABrowser() throws Exception {
        BridgeState.update(bs -> bs.mcpUrl = "https://droidpod.tail1.ts.net/mcp");
        String chrome = "com.android.chrome";
        a.app("Browser", page(chrome).add(Node.of(chrome, "android.widget.EditText", 0, 0, 320, 40)
                .id(chrome + ":id/url_bar").edit().text("droidpod.tail1.ts.net/approve/ab12")));
        assertEquals("protected_ui", call(PICTURES[0]).optString("error_code"));
        long left = leave(720);
        assertClean(call(PICTURES[0]), left + ClosingPages.CLOSING_MS);
    }
}
