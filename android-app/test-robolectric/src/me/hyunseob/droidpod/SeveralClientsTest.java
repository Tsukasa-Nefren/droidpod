package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.KeyguardManager;
import android.content.ClipboardManager;
import android.graphics.Rect;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.shadows.ShadowPowerManager;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

/** Two clients side by side: what the end of one, or a write to the clipboard, leaves to the other. */
@RunWith(RobolectricTestRunner.class)
public class SeveralClientsTest {
    private static final String MAIL = "com.example.mail", SHOP = "com.example.shop", VAULT = "com.x8bit.bitwarden";
    private static final String A = "client_a", B = "client_b";

    private A11y a;
    private RpcDispatcher rpc;
    private AgentOverlay overlay;
    private String pictureA, pictureB;
    private Node mail;
    private Runnable whenPressed = () -> { };

    @Before
    public void twoAppsSideBySide() {
        TestApp.reset();
        A11y.reset();
        ShadowPowerManager.clearWakeLocks();
        a = new A11y();
        PhoneAccessibilityService.instance = a.service;
        BridgeState.update(e -> e.serviceRunning = true);
        shadowOf(TestApp.app().getSystemService(PowerManager.class)).setIsInteractive(true);
        Prefs.setShowOverlay(a.service, true);
        overlay = new AgentOverlay(a.service);
        ReflectionHelpers.setField(PhoneAccessibilityService.class, a.service, "overlay", overlay);
        rpc = new RpcDispatcher(a.service);
        AccessibilityWindowInfo left = half(MAIL, 0);
        shadowOf(left).setActive(true);
        shadowOf(left).setFocused(true);
        shadowOf(a.service).setRootInActiveWindow(left.getRoot());
        half(SHOP, 160);
    }

    @After
    public void disconnect() {
        a.service.onDestroy();
        ShadowPowerManager.clearWakeLocks();
    }

    private AccessibilityWindowInfo half(String pkg, int x) {
        Node send = Node.of(pkg, "Button", x + 10, 100, x + 150, 160).text("Send").click();
        shadowOf(send.info).setOnPerformActionListener((action, args) -> {
            if (action == AccessibilityNodeInfo.ACTION_CLICK) whenPressed.run();
            return true;
        });
        Node root = Node.of(pkg, "FrameLayout", x, 0, x + 160, 470).add(send);
        if (pkg.equals(MAIL)) mail = root;
        return a.window(AccessibilityWindowInfo.TYPE_APPLICATION, pkg, new Rect(x, 0, x + 160, 470), root);
    }

    private JSONObject call(String client, String action, String params) throws Exception {
        return rpc.dispatch(action, new JSONObject(params).put(RpcDispatcher.PARAM_CALLER_ID, client),
                SystemClock.uptimeMillis() + 10_000, client, 30_000);
    }

    private JSONObject press(String client, String app) throws Exception {
        JSONObject out = call(client, "click", "{\"text\":\"Send\",\"window\":\"" + app + "\",\"settle\":\"none\"}");
        assertEquals(out.toString(), "sent", out.optString("outcome"));
        return out;
    }

    private void toast(String pkg, String text) {
        AccessibilityEvent e = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED);
        e.setClassName("android.widget.Toast");
        e.setPackageName(pkg);
        e.getText().add(text);
        a.service.onAccessibilityEvent(e);
    }

    private String messages(String client, String app) throws Exception {
        return call(client, "get_tree", "{\"settle\":\"none\",\"window\":\"" + app + "\"}").optString("messages");
    }

    /** Remembers a picture of the client as phone_screenshot does. Returns its file_id. */
    private String picture(String client) throws Exception {
        JSONObject p = new JSONObject().put(RpcDispatcher.PARAM_CALLER_ID, client);
        Screenshot shot = Screenshot.create(new Screenshot.ScreenContext(320, 470, 0, MAIL, 1), p, null);
        ReflectionHelpers.callInstanceMethod(a.service, "recordScreenshot",
                ClassParameter.from(JSONObject.class, p), ClassParameter.from(Screenshot.class, shot));
        return a.service.images.put(client, new byte[100], 1L);
    }

    private Object lastPicture(String client) throws Exception {
        return ReflectionHelpers.callInstanceMethod(a.service, "lastScreenshotFor",
                ClassParameter.from(JSONObject.class, new JSONObject().put(RpcDispatcher.PARAM_CALLER_ID, client)));
    }

    /** Both pressed Send, the last one last, both have a picture and a message neither has heard of. */
    private void bothAtWork(String last) throws Exception {
        press(last.equals(A) ? B : A, last.equals(A) ? SHOP : MAIL);
        press(last, last.equals(A) ? MAIL : SHOP);
        toast(MAIL, "Mail sent");
        toast(SHOP, "Order placed");
        pictureA = picture(A);
        pictureB = picture(B);
        shadowOf(Looper.getMainLooper()).idle();
        assertTrue(displayHeld());
        assertTrue(indicator());
    }

    private static boolean displayHeld() {
        PowerManager.WakeLock lock = ShadowPowerManager.getLatestWakeLock();
        return lock != null && lock.isHeld();
    }

    private boolean indicator() {
        shadowOf(Looper.getMainLooper()).idle();
        return ReflectionHelpers.<Boolean>getField(overlay, "visible");
    }

    /** The name on the indicator. */
    private String name() {
        return ReflectionHelpers.getField(ReflectionHelpers.getField(overlay, "view"), "shownOwner");
    }

    /** Whether the indicator is there after the time it takes to fade. */
    private boolean staysUp() {
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1));
        return indicator();
    }

    private static void revoke(String client, String answer) throws Exception {
        try (FakeTsfunnel server = new FakeTsfunnel()) {
            server.answer("/control/revoke", 200, answer);
            assertTrue(ControlClient.revokeClient(TestApp.app(), client));
        }
    }

    @Test
    public void revokingOneClientLeavesTheOtherAtWork() throws Exception {
        bothAtWork(B);
        revoke(A, "{\"ok\":true,\"display_in_use\":true}");

        assertNull("the revoked client's picture", lastPicture(A));
        assertNull(a.service.images.find(A, pictureA).entry);
        assertNotNull(lastPicture(B));
        assertNotNull(a.service.images.find(B, pictureB).entry);
        assertEquals("only one is counted", 100, a.service.images.bytes());
        assertTrue("the display", displayHeld());
        assertTrue("the indicator", indicator());
        assertTrue(messages(B, SHOP).contains("Order placed"));
        assertEquals("", messages(A, MAIL));
    }

    @Test
    public void theLastOneToUseTheScreenLeavesNoNameBehind() throws Exception {
        bothAtWork(A);
        assertEquals(A, name());
        revoke(A, "{\"ok\":true,\"display_in_use\":true}");
        assertTrue("the other one still holds a window", displayHeld());
        assertTrue(indicator());
        assertEquals(B, name());
        assertTrue(messages(B, SHOP).contains("Order placed"));

        revoke(B, "{\"ok\":true,\"display_in_use\":false}");
        assertFalse(displayHeld());
        assertFalse("nobody is left", staysUp());
    }

    private void pass(long ms) {
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms));
    }

    private void revokeA() {
        try {
            revoke(A, "{\"ok\":true,\"display_in_use\":true}");
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /** A call that outlives its client's access neither keeps the indicator up nor brings it back. */
    @Test
    public void aRevokedClientsRunningCallNoLongerCounts() throws Exception {
        whenPressed = () -> {
            assertTrue(indicator());
            revokeA();
            assertFalse("its access is gone", staysUp());
        };
        press(A, MAIL);
        assertFalse("nor when the call ends", staysUp());
    }

    @Test
    public void aRevokedClientsRunningCallLeavesTheIndicatorToTheOther() throws Exception {
        whenPressed = () -> {
            whenPressed = () -> {
                revokeA();
                assertTrue("the other one's call runs", staysUp());
                assertEquals(B, name());
            };
            try {
                press(B, SHOP);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        };
        press(A, MAIL);
        assertEquals(B, name());
        pass(27_000);
        assertTrue("the other one's lease", indicator());
        pass(4_000);
        assertFalse("nobody is left", indicator());
    }

    /** What A gets refused in its half while B's input runs in the other one. */
    private void refusedBesideAnInput(String action, String params) throws Exception {
        whenPressed = () -> {
            assertTrue(indicator());
            assertTrue(displayHeld());
            try {
                JSONObject out = call(A, action, params);
                assertEquals(out.toString(), "blocked_app", out.optString("error_code"));
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
            assertTrue("the indicator", staysUp());
            assertTrue("the display", displayHeld());
        };
        press(B, SHOP);
        pass(25_000);
        assertTrue("B's lease", indicator());
        pass(6_000);
        assertFalse("both leases are over", indicator());
    }

    @Test
    public void aRefusedPictureLeavesTheIndicatorToTheOther() throws Exception {
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, VAULT).commit();
        // An autofill suggestion inside the mail app.
        mail.add(Node.of(VAULT, "TextView", 10, 300, 100, 330).text("Fill in"));
        refusedBesideAnInput("screenshot", "{\"window\":\"" + MAIL + "\"}");
    }

    @Test
    public void aRefusedBarLeavesTheIndicatorToTheOther() throws Exception {
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, VAULT).commit();
        int bar = a.window(AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY, "bar", new Rect(0, 200, 8, 300),
                Node.of(VAULT, "FrameLayout", 0, 200, 8, 300)).getId();
        refusedBesideAnInput("get_tree", "{\"window\":" + bar + ",\"settle\":\"none\"}");
    }

    @Test
    public void aProtectedAppInFrontTakesTheIndicatorDownAtOnce() throws Exception {
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, VAULT).commit();
        whenPressed = () -> a.clear().app("Vault", Node.of(VAULT, "FrameLayout", 0, 0, 320, 470));
        call(A, "click", "{\"text\":\"Send\",\"window\":\"" + MAIL + "\",\"settle\":\"none\"}");
        assertFalse(indicator());
        assertFalse(displayHeld());
    }

    @Test
    public void droidPodsOwnScreenInFrontTakesTheIndicatorDownAtOnce() throws Exception {
        bothAtWork(B);
        a.clear().app("DroidPod", Node.of(BridgeService.PACKAGE, "FrameLayout", 0, 0, 320, 470)
                .add(Node.of(BridgeService.PACKAGE, "Button", 10, 10, 100, 60).text("Send").click()));
        assertEquals("protected_ui", call(A, "click", "{\"text\":\"Send\"}").optString("error_code"));
        assertFalse(indicator());
        assertFalse(displayHeld());
    }

    /** The other one gave the screen up while the revoked one still had it: nobody is left to light it for. */
    @Test
    public void theDisplayGoesWhenNobodyElseHoldsTheScreen() throws Exception {
        bothAtWork(B);
        assertTrue(call(B, "release", "{\"display_in_use\":true}").optBoolean("released"));
        assertTrue("the revoked one's lease still counts", displayHeld());
        revoke(A, "{\"ok\":true,\"display_in_use\":false}");
        assertFalse(displayHeld());
    }

    /** A call that outlived a pause takes along what its own client has read, and nothing of the others. */
    @Test
    public void aCallFromBeforeAPauseLeavesTheOthersTheirPictures() throws Exception {
        bothAtWork(B);
        whenPressed = () -> {
            InputPauseGuard.setPaused(TestApp.app(), true);
            InputPauseGuard.setPaused(TestApp.app(), false);
        };
        JSONObject out = call(A, "click", "{\"text\":\"Send\",\"window\":\"" + MAIL + "\",\"settle\":\"none\"}");
        assertEquals(out.toString(), "paused", out.optString("error_code"));
        assertNull(lastPicture(A));
        assertNotNull(lastPicture(B));
        assertNotNull(a.service.images.find(B, pictureB).entry);

        whenPressed = () -> InputPauseGuard.setPaused(TestApp.app(), true);
        call(A, "click", "{\"text\":\"Send\",\"window\":\"" + MAIL + "\",\"settle\":\"none\"}");
        assertNull("while it is paused nobody keeps one", lastPicture(B));
    }

    @Test
    public void revokingEveryoneForgetsEverything() throws Exception {
        bothAtWork(B);
        try (FakeTsfunnel server = new FakeTsfunnel()) {
            server.answer("/control/revoke_all", 200, "{\"ok\":true,\"revoked_clients\":2}");
            assertEquals(2, ControlClient.revokeAll(TestApp.app()));
        }
        assertNull(lastPicture(B));
        assertEquals(0, a.service.images.size());
        assertFalse(displayHeld());
        assertFalse(indicator());
        assertEquals("", messages(B, SHOP));
    }

    /** A message both could have caused stays for the one that is left. */
    @Test
    public void aSharedMessageStaysForTheOther() throws Exception {
        press(B, MAIL);
        press(A, MAIL);
        toast(MAIL, "Mail sent");
        revoke(A, "{\"ok\":true}");
        assertTrue(messages(B, MAIL).contains("Mail sent"));
    }

    private JSONObject clipboard(String params) {
        FutureTask<JSONObject> other = new FutureTask<>(() -> call(B, "clipboard", params));
        new Thread(other).start();
        try {
            return other.get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    public void aClipboardWriteRunsBesideAnInput() throws Exception {
        JSONObject[] during = new JSONObject[2];
        whenPressed = () -> {
            during[0] = clipboard("{\"action\":\"write\",\"text\":\"hello\"}");
            during[1] = clipboard("{\"action\":\"read\"}");
        };
        press(A, MAIL);
        assertEquals(during[0].toString(), "sent", during[0].optString("outcome"));
        assertEquals("a read takes the focus", "busy", during[1].optString("error_code"));
        assertEquals("hello", TestApp.app().getSystemService(ClipboardManager.class).getPrimaryClip().getItemAt(0).getText().toString());
        indicator();
        assertEquals("the indicator is still the other one's", A, name());

        // On its own it takes neither.
        overlay.hideNow();
        ShadowPowerManager.clearWakeLocks();
        clipboard("{\"action\":\"write\",\"text\":\"again\"}");
        assertFalse(indicator());
        assertFalse(displayHeld());
    }

    @Test
    public void aClipboardWriteKeepsTheScreenGuards() throws Exception {
        String write = "{\"action\":\"write\",\"text\":\"hello\"}";
        PowerManager power = TestApp.app().getSystemService(PowerManager.class);
        shadowOf(power).setIsInteractive(false);
        assertEquals("screen_off", call(B, "clipboard", write).optString("error_code"));
        shadowOf(power).setIsInteractive(true);
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, SHOP).commit();
        assertEquals("blocked_app", call(B, "clipboard", write).optString("error_code"));
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, "").putBoolean(Prefs.KEY_PAUSED, true).commit();
        assertEquals("paused", call(B, "clipboard", write).optString("error_code"));
        assertFalse(TestApp.app().getSystemService(ClipboardManager.class).hasPrimaryClip());
    }

    /** With the screen on, wake changes nothing and waits for nobody. */
    @Test
    public void wakeRunsBesideAnInputOfAnother() throws Exception {
        JSONObject[] woken = new JSONObject[1];
        whenPressed = () -> {
            try {
                woken[0] = call(B, "global_action", "{\"action\":\"wake\"}");
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        };
        press(A, MAIL);
        assertEquals(woken[0].toString(), "sent", woken[0].optString("outcome"));
        assertTrue(woken[0].toString(), woken[0].getBoolean("already_on"));

        // Nor does it end what a find of the other one may still add ids to.
        AtomicLong inputs = ReflectionHelpers.getField(a.service, "inputSeq");
        long before = inputs.get();
        call(B, "global_action", "{\"action\":\"wake\"}");
        assertEquals(before, inputs.get());
    }

    /** A dark screen or a lock screen is woken by one call at a time, and never while DroidPod is paused. */
    @Test
    public void wakeStillTakesTheScreenWhenItHasSomethingToDo() throws Exception {
        String wake = "{\"action\":\"wake\"}";
        PowerManager power = TestApp.app().getSystemService(PowerManager.class);
        KeyguardManager keyguard = TestApp.app().getSystemService(KeyguardManager.class);
        JSONObject[] during = new JSONObject[2];
        whenPressed = () -> {
            try {
                shadowOf(power).setIsInteractive(false);
                during[0] = call(B, "global_action", wake);
                shadowOf(power).setIsInteractive(true);
                shadowOf(keyguard).setKeyguardLocked(true);
                during[1] = call(B, "global_action", wake);
                shadowOf(keyguard).setKeyguardLocked(false);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        };
        press(A, MAIL);
        for (JSONObject d : during) assertEquals(d.toString(), "busy", d.optString("error_code"));

        TestApp.prefs().edit().putBoolean(Prefs.KEY_PAUSED, true).commit();
        assertEquals("paused", call(B, "global_action", wake).optString("error_code"));
        shadowOf(power).setIsInteractive(false);
        assertEquals("paused", call(B, "global_action", wake).optString("error_code"));
        assertFalse("the screen stays off", power.isInteractive());
    }

    private String log(String client) throws Exception {
        return rpc.dispatch("status", new JSONObject().put(RpcDispatcher.PARAM_CALLER_ID, client),
                SystemClock.uptimeMillis() + 10_000, client, 0).getJSONArray("last_actions").toString();
    }

    private static int entries(String log) throws Exception {
        return new org.json.JSONArray(log).length();
    }

    /** After a lost answer the list is asked what became of the input: it is the caller's own. */
    @Test
    public void aLostAnswerIsFoundBesideABusyNeighbour() throws Exception {
        call(A, "click", "{\"text\":\"Send\",\"window\":\"" + MAIL + "\",\"return_tree\":false,\"settle\":\"none\"}"); // the answer is lost
        for (int i = 0; i < 5; i++) call(B, "scroll", "{\"window\":\"" + SHOP + "\",\"return_tree\":false,\"settle\":\"none\"}");
        String mine = log(A);
        assertTrue("A sees " + mine, mine.contains("phone_click"));
        assertFalse("A sees " + mine, mine.contains("phone_scroll"));
        assertEquals(1, entries(mine));
        assertEquals(5, entries(log(B)));
    }

    /** The same words in the other half: the neighbour's is not taken for one's own. */
    @Test
    public void theNeighboursInputIsNotTakenForOnesOwn() throws Exception {
        press(B, SHOP);
        String mine = log(A);
        assertEquals("A, who did nothing, sees " + mine, 0, entries(mine));
    }

    /** A short pause makes an outcome unknown, and that is what the list is asked about. */
    @Test
    public void aShortPauseLeavesTheClientsOwnInputs() throws Exception {
        press(A, MAIL);
        whenPressed = () -> {
            InputPauseGuard.setPaused(a.service, true);
            InputPauseGuard.setPaused(a.service, false);
        };
        JSONObject out = call(A, "click", "{\"text\":\"Send\",\"window\":\"" + MAIL + "\",\"settle\":\"none\"}");
        whenPressed = () -> { };
        assertEquals(out.toString(), "paused", out.optString("error_code"));
        assertEquals(out + " and then " + log(A), 2, entries(log(A)));
    }

    /** Access that ended leaves nothing for a client that comes back, and the others keep theirs. */
    @Test
    public void revokingAClientDropsOnlyItsInputs() throws Exception {
        press(A, MAIL);
        press(B, SHOP);
        revoke(A, "{\"ok\":true,\"display_in_use\":true}");
        assertEquals(0, entries(log(A)));
        assertEquals(1, entries(log(B)));
    }

    @Test
    public void theListIsBoundedWhateverTheNumberOfClients() throws Exception {
        for (int c = 0; c < 20; c++) for (int i = 0; i < 7; i++) press("client_" + c, i % 2 == 0 ? MAIL : SHOP);
        java.util.Collection<?> all = ReflectionHelpers.getStaticField(RpcDispatcher.class, "journal");
        assertTrue("" + all.size(), all.size() <= 40);
        assertEquals(5, entries(log("client_19")));
        assertEquals(0, entries(log("client_0")));
        assertEquals("not back to the start for anybody", "", note("client_19") + note("client_0") + note(A));
    }

    private String note(String client) throws Exception {
        return rpc.dispatch("status", new JSONObject().put(RpcDispatcher.PARAM_CALLER_ID, client),
                SystemClock.uptimeMillis() + 10_000, client, 0).optString("last_actions_note");
    }

    /** After a restart an empty list is no proof that nothing was sent. */
    @Test
    public void theListSaysWhereItBeginsUntilOnesOwnInputsAreMissing() throws Exception {
        for (int i = 0; i <= 5; i++) {
            assertEquals(i, entries(log(A)));
            assertTrue(i + note(A), note(A).matches("DroidPod started at \\d+\\. .*may still have gone out\\."));
            press(A, MAIL);
        }
        assertEquals("the first one is gone", "", note(A));
        assertFalse("nothing of the neighbour's is", note(B).isEmpty());
        for (int i = 0; i < 7; i++) press(A, MAIL);
        assertEquals("", note(A));
        assertFalse(note(B).isEmpty());
    }
}
