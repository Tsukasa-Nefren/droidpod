package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.res.Resources;
import android.graphics.Rect;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.os.UserHandle;
import android.service.notification.StatusBarNotification;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowAccessibilityService.GestureDispatch;
import org.robolectric.shadows.ShadowSystemClock;

/** The notification shade while a protected app has a notification in it: its whole row is off limits, the others work. */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ShadeRowsTest {
    private static final String BANK = "com.acme.bank", CHAT = "org.example.chat", SHOP = "org.example.shop";
    private static final String UI = "com.android.systemui";

    /** Android tells a service what has the focus; Robolectric does not. */
    public static class Focusing extends PhoneAccessibilityService {
        AccessibilityNodeInfo focus;

        @Override
        public AccessibilityNodeInfo findFocus(int type) {
            return focus;
        }
    }

    private A11y a;
    private RpcDispatcher rpc;
    private NotificationBridgeService listener;
    /** What the service pressed. */
    private final StringBuilder pressed = new StringBuilder();
    private Node pay, reply, answer, clear, list;

    @Before
    public void setup() {
        TestApp.reset();
        A11y.reset();
        TestApp.allow(true, true, true, true);
        listener = NotificationBridgeService.instance;
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, BANK).commit();
        a = new A11y(Focusing.class);
        PhoneAccessibilityService.instance = a.service;
        rpc = new RpcDispatcher(a.service);
        post(CHAT, 2, "Ann", "See you at noon");
    }

    private void post(String pkg, int id, String title, String text) {
        Notification n = new Notification.Builder(TestApp.app(), "c").setContentTitle(title).setContentText(text).build();
        listener.onNotificationPosted(new StatusBarNotification(pkg, pkg, id, null, 10100 + id, 1, 0, n,
                UserHandle.getUserHandleForUid(Process.myUid()), 1_765_500_000_000L + id));
    }

    private Node view(String cls, int l, int t, int r, int b) {
        Node n = Node.of(UI, "android.widget." + cls, l, t, r, b);
        shadowOf(n.info).setOnPerformActionListener((action, args) -> {
            pressed.append(n.info.getText()).append(' ');
            return true;
        });
        return n;
    }

    private Node row(int top, String title, String text) {
        return view("FrameLayout", 10, top, 300, top + 80).id(UI + ":id/expandableNotificationRow").click().longClick().add(
                view("TextView", 60, top, 200, top + 20).text("\u2022"),
                view("TextView", 60, top + 20, 200, top + 40).text(title),
                view("TextView", 60, top + 40, 200, top + 60).text(text));
    }

    /** The shade with the bank's notification at 100, Ann's at 200 and "Clear all" at 300. */
    private void shade(String bankTitle, String bankText) {
        pay = view("Button", 60, 160, 120, 180).text("Pay").desc("Pay now").click();
        answer = view("EditText", 130, 160, 200, 180).text("draft").edit();
        reply = view("Button", 60, 260, 120, 280).text("Reply").click();
        clear = view("Button", 200, 300, 300, 330).id(UI + ":id/dismiss_text").text("Clear all").click();
        list = view("ScrollView", 0, 0, 310, 470).id(UI + ":id/notification_stack_scroller").scroll().add(
                row(100, bankTitle, bankText).add(pay, answer), row(200, "Ann", "See you at noon").add(reply), clear);
        a.clear();
        AccessibilityWindowInfo w = a.window(AccessibilityWindowInfo.TYPE_SYSTEM, "Notification shade",
                new Rect(0, 0, 320, 470), view("FrameLayout", 0, 0, 320, 470).add(list));
        shadowOf(w).setActive(true);
        shadowOf(w).setFocused(true);
        shadowOf(a.service).setRootInActiveWindow(w.getRoot());
    }

    /** One call, with every gesture it sends carried out. */
    private JSONObject call(String action, String params) throws Exception {
        FutureTask<JSONObject> task = new FutureTask<>(() -> rpc.dispatch(action,
                new JSONObject(params), SystemClock.uptimeMillis() + 8000, "test", 0));
        new Thread(task).start();
        int done = gestures();
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!task.isDone() && System.nanoTime() < end) {
            List<GestureDispatch> all = shadowOf(a.service).getGesturesDispatched();
            if (all.size() > done) {
                GestureDispatch g = all.get(done++);
                g.callback().onCompleted(g.description());
            }
            Thread.sleep(2);
            ShadowSystemClock.advanceBy(Duration.ofMillis(4));
        }
        return task.get(1, TimeUnit.SECONDS);
    }

    private JSONObject input(String action, String params) throws Exception {
        return call(action, new JSONObject(params).put("return_tree", false).toString());
    }

    private int gestures() {
        return shadowOf(a.service).getGesturesDispatched().size();
    }

    private void refused(String action, String params) throws Exception {
        int before = gestures();
        JSONObject r = input(action, params);
        assertEquals(action + params + r, "blocked_notification", r.optString("error_code"));
        assertEquals(action + params + r, "not_sent", r.optString("outcome"));
        assertEquals(action + params, before, gestures());
        assertEquals(action + params, "", pressed.toString());
        assertTrue(action + params, shadowOf(a.service).getGlobalActionsPerformed().isEmpty());
    }

    private void sent(String action, String params) throws Exception {
        JSONObject r = input(action, params);
        assertEquals(action + params + r, "sent", r.optString("outcome"));
    }

    private String tree() throws Exception {
        return a.service.captureScreen(new JSONObject("{\"only_interactive\":false}")).toString();
    }

    private static int idOf(String tree, String label) throws Exception {
        for (String line : new JSONObject(tree).getString("tree").split("\n")) {
            if (line.contains("\"" + label + "\"")) return Integer.parseInt(line.substring(1, line.indexOf(']')));
        }
        throw new AssertionError(label + " is not in " + tree);
    }

    @Test
    public void nothingOfTheRowCanBeRead() throws Exception {
        shade("Card payment", "Your code is 482913");
        assertTrue("nobody's notification is protected yet", tree().contains("Pay now"));
        post(BANK, 1, "Card payment", "Your code is 482913");
        String tree = tree();
        for (String s : new String[] {"Pay", "482913", "draft", "[10,100,300,180]"}) assertFalse(s + tree, tree.contains(s));
        for (String s : new String[] {"Ann", "Reply", "Clear all"}) assertTrue(s + tree, tree.contains(s));
        assertEquals("one row, one count", 1, new JSONObject(tree).getInt("hidden_protected"));
        assertEquals(0, call("find", "{\"desc\":\"Pay now\"}").getInt("count"));
        assertEquals(1, call("find", "{\"text\":\"Reply\"}").getInt("count"));
        String items = call("read_list", "{\"max_scrolls\":0}").toString();
        assertTrue(items, items.contains("Ann"));
        assertFalse(items, items.contains("Pay") || items.contains("482913"));
        assertEquals("blocked_notification", call("screenshot", "{}").optString("error_code"));

        Prefs.setSensitiveGuard(TestApp.app(), false);
        assertTrue(tree().contains("Pay now"));
        Prefs.setSensitiveGuard(TestApp.app(), true);

        // The name of a group in it gives the row away like a text.
        shade("", "");
        ((AccessibilityNodeInfo) list.kids().get(0).kids().get(1).info).setContainerTitle("Your code is 482913");
        tree = tree();
        assertFalse(tree, tree.contains("Pay now") || tree.contains("482913"));
        assertTrue(tree, tree.contains("Reply"));
    }

    @Test
    public void noInputReachesTheRow() throws Exception {
        shade("Card payment", "Your code is 482913");
        int old = idOf(tree(), "Pay");
        post(BANK, 1, "Card payment", "Your code is 482913");

        refused("click", "{\"node_id\":" + old + "}");
        refused("scroll", "{\"node_id\":" + old + "}");
        refused("type", "{\"node_id\":" + old + ",\"text\":\"x\"}");
        assertEquals("no_match", input("click", "{\"target\":{\"desc\":\"Pay now\"}}").optString("error_code"));
        for (String more : new String[] {"", ",\"long_click\":true", ",\"double_click\":true"}) {
            refused("click", "{\"x\":90,\"y\":170" + more + "}");
        }
        refused("scroll", "{\"x1\":100,\"y1\":140,\"x2\":300,\"y2\":140}");
        // The list takes a swipe that starts beside a row for one of that row.
        refused("scroll", "{\"x1\":4,\"y1\":140,\"x2\":300,\"y2\":140}");
        refused("drag", "{\"x1\":100,\"y1\":140,\"x2\":300,\"y2\":240,\"hold_ms\":0}");
        refused("drag", "{\"x1\":100,\"y1\":240,\"x2\":100,\"y2\":140}");
        refused("pinch", "{\"center_x\":150,\"center_y\":140,\"scale\":2}");
        assertEquals("", pressed.toString());

        sent("click", "{\"target\":{\"text\":\"Reply\"}}");
        assertEquals("Reply ", pressed.toString());
        int before = gestures();
        sent("click", "{\"x\":90,\"y\":270}");
        sent("scroll", "{\"x1\":100,\"y1\":240,\"x2\":100,\"y2\":20}");
        assertEquals("a swipe that only passes over it scrolls the shade", before + 2, gestures());

        Prefs.setSensitiveGuard(TestApp.app(), false);
        sent("click", "{\"x\":90,\"y\":170}");
    }

    @Test
    public void noKeyReachesTheRow() throws Exception {
        shade("Card payment", "Your code is 482913");
        post(BANK, 1, "Card payment", "Your code is 482913");
        answer.focus();
        ((Focusing) a.service).focus = answer.info;
        refused("type", "{\"text\":\"x\"}");
        refused("key", "{\"key\":\"enter\"}");
        ((Focusing) a.service).focus = pay.info;
        refused("key", "{\"key\":\"dpad_center\"}");
        ((Focusing) a.service).focus = reply.info;
        sent("key", "{\"key\":\"dpad_center\"}");
    }

    @Test
    public void clearAllWaitsForTheOwner() throws Exception {
        shade("Card payment", "Your code is 482913");
        tree();
        post(BANK, 1, "Card payment", "Your code is 482913");
        refused("click", "{\"target\":{\"text\":\"Clear all\"}}");
        refused("click", "{\"x\":250,\"y\":315}");
        listener.onNotificationRemoved(new StatusBarNotification(BANK, BANK, 1, null, 10101, 1, 0,
                new Notification(), UserHandle.getUserHandleForUid(Process.myUid()), 1));
        sent("click", "{\"target\":{\"text\":\"Clear all\"}}");
        assertEquals("Clear all ", pressed.toString());
    }

    @Test
    public void aCodeAndroidKeepsFromDroidPodIsNotShown() throws Exception {
        Resources system = Resources.getSystem();
        String notice = system.getString(system.getIdentifier("redacted_notification_message", "string", "android"));
        shade("Card payment", "Your code is 482913");
        post(SHOP, 3, "Acme Shop", notice);
        assertTrue("an app nobody protects", tree().contains("482913"));
        a.service.guardPixels();

        post(BANK, 1, "Acme Bank", notice);
        assertFalse("the notice is not in the shade, so it hides nothing by itself",
                NotificationBridgeService.protectedTexts().contains("acme bank"));
        String tree = tree();
        assertFalse(tree, tree.contains("482913") || tree.contains("Pay now"));
        assertTrue("a row that is known to be another app's", tree.contains("See you at noon") && tree.contains("Clear all"));
        refused("click", "{\"x\":90,\"y\":170}");
        assertEquals("blocked_notification", call("screenshot", "{}").optString("error_code"));
        sent("click", "{\"target\":{\"text\":\"Reply\"}}");

        // An ordinary app's code, withheld as well, is not told from it.
        post(CHAT, 2, "Ann", "Something newer");
        assertFalse(tree().contains("See you at noon"));
    }

    // ------------------------------------------------ Android has not connected the listener

    /** Android could not hand over what is up when it connected this one. */
    public static class Unread extends NotificationBridgeService {
        @Override public StatusBarNotification[] getActiveNotifications() { return null; }
    }

    /** Android hands it over only after some tries: it answers null, then throws, and so on. */
    public static class Late extends NotificationBridgeService {
        int asked, failing;

        @Override public StatusBarNotification[] getActiveNotifications() {
            if (asked++ >= failing) return super.getActiveNotifications();
            if (asked % 2 == 0) throw new SecurityException("not connected yet");
            return null;
        }
    }

    private static Late late(int failing) {
        Late late = Robolectric.buildService(Late.class).get();
        late.failing = failing;
        shadowOf(late).addActiveNotification(up(BANK, 1, "Card payment", "Your code is 482913"));
        shadowOf(late).addActiveNotification(up(CHAT, 2, "Ann", "See you at noon"));
        return late;
    }

    /** A new process: the accessibility service is back, the listener is not. */
    private void restarted(boolean granted, String guarded) {
        TestApp.reset();
        TestApp.allow(true, true, false, true);
        TestApp.setListenerGranted(granted);
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, guarded).commit();
        PhoneAccessibilityService.instance = a.service;
        pressed.setLength(0);
    }

    private static StatusBarNotification up(String pkg, int id, String title, String text) {
        Notification n = new Notification.Builder(TestApp.app(), "c").setContentTitle(title).setContentText(text).build();
        return new StatusBarNotification(pkg, pkg, id, null, 10100 + id, 1, 0, n, UserHandle.getUserHandleForUid(Process.myUid()), 1_765_500_000_000L + id);
    }

    @Test
    public void untilTheListenerIsConnectedARowMayBeAnybodys() throws Exception {
        shade("Card payment", "Your code is 482913");
        int old = idOf(tree(), "Pay");
        restarted(true, BANK);
        String tree = tree();
        for (String s : new String[] {"Pay", "482913", "See you at noon", "Reply"}) assertFalse(s + tree, tree.contains(s));
        assertTrue(tree, tree.contains("Clear all"));
        assertEquals(2, new JSONObject(tree).getInt("hidden_protected"));
        assertEquals("no_match", input("click", "{\"target\":{\"desc\":\"Pay now\"}}").optString("error_code"));
        refused("click", "{\"node_id\":" + old + "}");
        refused("click", "{\"x\":90,\"y\":170}");
        refused("click", "{\"x\":90,\"y\":270}");
        refused("scroll", "{\"x1\":100,\"y1\":140,\"x2\":300,\"y2\":140}");
        refused("click", "{\"target\":{\"text\":\"Clear all\"}}");
        for (JSONObject r : new JSONObject[] {input("click", "{\"x\":90,\"y\":170}"), input("click", "{\"target\":{\"text\":\"Clear all\"}}"), call("screenshot", "{}")}) {
            assertEquals(r.toString(), "blocked_notification", r.optString("error_code"));
            assertTrue(r.toString(), r.getString("error").contains("has not connected DroidPod's notification listener"));
            assertTrue(r.toString(), r.getString("hint").contains("wait a moment") && r.getString("hint").contains("phone_status.issues"));
        }

        // It comes, and tells whose they are.
        NotificationBridgeService late = Robolectric.buildService(NotificationBridgeService.class).get();
        shadowOf(late).addActiveNotification(up(BANK, 1, "Card payment", "Your code is 482913"));
        shadowOf(late).addActiveNotification(up(CHAT, 2, "Ann", "See you at noon"));
        late.onListenerConnected();
        tree = tree();
        assertFalse(tree, tree.contains("482913"));
        assertTrue(tree, tree.contains("See you at noon"));
        JSONObject r = input("click", "{\"x\":90,\"y\":170}");
        assertTrue(r.toString(), r.getString("error").contains("from an app protected") && !r.has("hint"));
        sent("click", "{\"target\":{\"text\":\"Reply\"}}");

        // It goes, and what it heard of before is still known.
        late.onListenerDisconnected();
        tree = tree();
        assertTrue(tree, tree.contains("See you at noon"));
        shade("Parcel", "It is at the door");
        assertFalse("came since, from whomever", tree().contains("at the door"));
        late.onListenerConnected();
        assertTrue("another app's, as far as can be told", tree().contains("at the door"));
    }

    @Test
    public void nothingChangesWhereTheListenerIsNotMissed() throws Exception {
        shade("Card payment", "Your code is 482913");
        for (String why : new String[] {"no access granted", "nothing protected", "guard off"}) {
            restarted(!why.startsWith("no access"), why.startsWith("nothing") ? "" : BANK);
            if (why.startsWith("guard")) Prefs.setSensitiveGuard(TestApp.app(), false);
            String tree = tree();
            assertTrue(why + tree, tree.contains("482913") && tree.contains("See you at noon"));
            assertEquals(why, "", pixels());
            sent("click", "{\"x\":90,\"y\":170}");
            sent("click", "{\"target\":{\"text\":\"Clear all\"}}");
        }
    }

    @Test
    public void whatCouldNotBeReadIsNotKnown() throws Exception {
        shade("Card payment", "Your code is 482913");
        restarted(true, BANK);
        Robolectric.buildService(Unread.class).get().onListenerConnected();
        assertFalse(tree().contains("482913"));
        assertEquals("blocked_notification", pixels());
    }

    @Test
    public void whatCouldNotBeReadIsReadAgain() throws Exception {
        shade("Card payment", "Your code is 482913");
        restarted(true, BANK);
        Late late = late(1);
        late.onListenerConnected();
        assertFalse(tree().contains("See you at noon"));
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1900));
        assertEquals("not before 2 s", 1, late.asked);
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200));
        String tree = tree();
        assertTrue(tree, tree.contains("See you at noon"));
        assertFalse(tree, tree.contains("482913"));
        sent("click", "{\"target\":{\"text\":\"Reply\"}}");
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(10));
        assertEquals("it has been read", 2, late.asked);
        JSONObject list = call("get_notifications", "{}");
        assertEquals(list.toString(), 1, list.getJSONArray("notifications").length());
    }

    @Test
    public void theReadingIsRepeatedMoreAndMoreSeldomAndOnlyWhileConnected() throws Exception {
        shade("Card payment", "Your code is 482913");
        restarted(true, BANK);
        Late late = late(1000);
        late.onListenerConnected();
        // After 2, 4, 8, 16, 32 and then every 60 s.
        for (int[] when : new int[][] {{2, 2}, {4, 3}, {8, 4}, {16, 5}, {32, 6}, {60, 7}, {60, 8}, {59, 8}}) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(when[0]));
            assertEquals("after " + when[0] + " s more", when[1], late.asked);
        }
        late.onListenerDisconnected();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(5));
        assertEquals("disconnected", 8, late.asked);

        // Connected again it begins anew, and ends when Android connects another one.
        late.onListenerConnected();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2));
        assertEquals(10, late.asked);
        late(0).onListenerConnected();
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(5));
        assertEquals("another one took over", 10, late.asked);
        assertTrue(tree().contains("See you at noon"));
    }

    /** The grant is asked for again: the owner can give or take it at any time. */
    @Test
    public void aGrantThatEndsCountsWithinASecond() throws Exception {
        shade("Card payment", "Your code is 482913");
        restarted(true, BANK);
        assertFalse(tree().contains("482913"));
        shadowOf(TestApp.app().getSystemService(NotificationManager.class)).setNotificationListenerAccessGranted(
                new ComponentName(TestApp.app(), NotificationBridgeService.class), false);
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1));
        assertTrue(tree().contains("482913"));
    }

    // ------------------------------------------------ another DroidPod beside this one

    private static final String OTHER = BridgeService.PACKAGE + ".fold6", SERVING = "Serving MCP over Tailscale Funnel.";

    /** As an edition finds the official app, with the owner's switch off: installed, and its service is running. */
    static void anotherDroidPod() {
        Prefs.setSensitiveGuard(TestApp.app(), false);
        PackageInfo p = new PackageInfo();
        p.packageName = OTHER;
        p.applicationInfo = new ApplicationInfo();
        p.applicationInfo.packageName = OTHER;
        p.applicationInfo.nonLocalizedLabel = "DroidPod";
        shadowOf(TestApp.app().getPackageManager()).installPackage(p);
        running(OTHER, "DroidPod", SERVING);
    }

    /** A notification that stays, with the id of DroidPod's status line. */
    private static void running(String pkg, String title, String text) {
        Notification n = new Notification.Builder(TestApp.app(), "c").setContentTitle(title).setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text)).setOngoing(true).build();
        NotificationBridgeService.instance.onNotificationPosted(new StatusBarNotification(pkg, pkg, 1, null, 10200, 1, 0, n,
                UserHandle.getUserHandleForUid(Process.myUid()), 1_765_500_000_000L));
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
    public void theStatusLineOfAnotherDroidPodStopsNoPicture() throws Exception {
        shade("DroidPod", SERVING);
        anotherDroidPod();
        assertEquals("", pixels());
        ShadowSystemClock.advanceBy(Duration.ofMinutes(5));
        assertEquals("", pixels());
        JSONObject shot = call("screenshot", "{}");
        assertFalse(shot.toString(), "blocked_notification".equals(shot.optString("error_code")));

        // The row itself is as far away as any.
        String tree = tree();
        assertFalse(tree, tree.contains("Serving") || tree.contains("Pay"));
        assertTrue(tree, tree.contains("See you at noon"));
        assertEquals(1, new JSONObject(tree).getInt("hidden_protected"));
        assertEquals(0, call("find", "{\"desc\":\"Pay now\"}").getInt("count"));
        refused("click", "{\"x\":90,\"y\":170}");
        refused("scroll", "{\"x1\":100,\"y1\":140,\"x2\":300,\"y2\":140}");
        sent("click", "{\"target\":{\"text\":\"Clear all\"}}");
    }

    /** It is up for good where only one of the two has its accessibility service on. */
    @Test
    public void theAlertOfAnotherDroidPodStopsNoPicture() throws Exception {
        String title = "Accessibility service is off", body = "Agents can no longer read or use the screen.";
        shade(title, body);
        anotherDroidPod();
        post(OTHER, BridgeService.ALERT_NOTIFICATION_ID, title, body);
        assertEquals("", pixels());
        assertFalse(tree().contains("Agents can no longer"));
        refused("click", "{\"x\":90,\"y\":170}");
        refused("click", "{\"target\":{\"text\":\"Clear all\"}}");
    }

    @Test
    public void whateverElseIsHiddenStaysOutOfPictures() throws Exception {
        anotherDroidPod();
        String title = "DroidPod 9.9 is available", body = "Tap to install the update.";
        shade(title, body);
        for (int id : new int[] {3, 7, 4102}) {
            post(OTHER, id, title, body);
            assertEquals("another notification of it, " + id, "blocked_notification", pixels());
            assertFalse(tree().contains("Tap to install"));
            refused("click", "{\"x\":90,\"y\":170}");
            listener.onNotificationRemoved(new StatusBarNotification(OTHER, OTHER, id, null, 10100 + id, 1, 0,
                    new Notification(), UserHandle.getUserHandleForUid(Process.myUid()), 1));
            assertEquals("", pixels());
        }
        // The system UI's list of active apps names it beside a button that stops it.
        shade("DroidPod", "9 hr");
        assertEquals("blocked_notification", pixels());
        refused("click", "{\"x\":90,\"y\":170}");
        // Android's notice in place of its text: what the shade shows is not known.
        Resources system = Resources.getSystem();
        post(OTHER, BridgeService.ALERT_NOTIFICATION_ID, "DroidPod", system.getString(system.getIdentifier("redacted_notification_message", "string", "android")));
        shade("Something", "that nobody knows");
        assertEquals("blocked_notification", pixels());
        listener.onNotificationRemoved(new StatusBarNotification(OTHER, OTHER, 2, null, 10102, 1, 0,
                new Notification(), UserHandle.getUserHandleForUid(Process.myUid()), 1));
        assertEquals("", pixels());

        // A protected app's running notification has the same id.
        Prefs.setSensitiveGuard(TestApp.app(), true);
        shade("Card payment", "Your code is 482913");
        assertEquals("", pixels());
        running(BANK, "Card payment", "Your code is 482913");
        assertEquals("blocked_notification", pixels());
        assertFalse(tree().contains("482913"));
    }

    @Test
    public void aGroupIsInAPictureOnlyWhenAllOfItMayBe() throws Exception {
        anotherDroidPod();
        shade("Ann", "See you at noon");
        String title = "DroidPod 9.9 is available", body = "Tap to install the update.";
        Node group = view("FrameLayout", 10, 340, 300, 460).id(UI + ":id/expandableNotificationRow").add(
                view("TextView", 60, 340, 200, 350).text("DroidPod"), row(350, "DroidPod", SERVING));
        list.add(group);
        assertEquals("", pixels());
        assertFalse(tree().contains("Serving"));
        post(OTHER, 3, title, body);
        group.add(row(400, title, body));
        assertEquals("blocked_notification", pixels());
    }

    /** Its name and its status line are words like others where they are not its row. */
    @Test
    public void rowsThatNameAnotherDroidPodKeepTheirText() throws Exception {
        shade("Mail", "3 new messages: DroidPod release, Lunch");
        anotherDroidPod();
        assertEquals("", pixels());
        assertTrue(tree().contains("DroidPod release"));
        sent("click", "{\"target\":{\"desc\":\"Pay now\"}}");
        pressed.setLength(0);

        shade("DroidPod Fold6", "Serving MCP on your Tailnet only.");
        running(BridgeService.PACKAGE, "DroidPod Fold6", "Serving MCP on your Tailnet only.");
        assertEquals("", pixels());
        String tree = tree();
        assertTrue("this app's own row: " + tree, tree.contains("DroidPod Fold6") && tree.contains("Tailnet only"));
    }
}
