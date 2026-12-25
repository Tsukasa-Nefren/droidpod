package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.accessibilityservice.AccessibilityService;
import android.app.Application;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.PendingIntent;
import android.app.Person;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.os.UserHandle;
import android.service.notification.StatusBarNotification;
import android.widget.RemoteViews;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowSystemClock;

/** phone_notification_action: what it presses, and everything that keeps it from pressing (NotificationActions). */
@RunWith(RobolectricTestRunner.class)
public class NotificationActionTest {
    private static final String SHOP = "com.example.shop";
    private static final String BANK = "com.x8bit.bitwarden";
    private static final String AGENT = "client_a";
    /** What tsfunnel sends along when the client holds the whole screen, and when it does not. */
    private static final long SCREEN = 30_000, NO_SCREEN = 0;

    private Application app;
    private A11y a;
    private NotificationBridgeService listener;
    private RpcDispatcher rpc;

    @Before
    public void phoneWithAnOpenApp() {
        TestApp.reset();
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, BANK).commit();
        TestApp.allow(true, false, true, true);
        A11y.reset();
        a = new A11y();
        a.app("App", Node.of("com.example.app", "View", 0, 0, 320, 470));
        PhoneAccessibilityService.instance = a.service;
        listener = NotificationBridgeService.instance;
        rpc = new RpcDispatcher(a.service);
        app = TestApp.app();
        shadowOf(app.getSystemService(PowerManager.class)).setIsInteractive(true);
        while (shadowOf(app).getNextStartedActivity() != null) { }
        shadowOf(app).clearBroadcastIntents();
    }

    // ---- The app that posts

    private PendingIntent activity(String name) {
        return from(SHOP, PendingIntent.getActivity(app, name.hashCode(), new Intent(name), PendingIntent.FLAG_IMMUTABLE));
    }

    private PendingIntent broadcast(String name) {
        return from(SHOP, PendingIntent.getBroadcast(app, name.hashCode(), new Intent(name), PendingIntent.FLAG_IMMUTABLE));
    }

    private static PendingIntent from(String pkg, PendingIntent intent) {
        shadowOf(intent).setCreatorPackage(pkg);
        return intent;
    }

    private static Notification.Action button(String title, PendingIntent intent) {
        return new Notification.Action.Builder(null, title, intent).build();
    }

    /** A parcel: a tap opens the shop, Archive works in the background, Track opens a page. */
    private Notification.Builder parcel(String title) {
        return new Notification.Builder(app, "c").setContentTitle(title).setContentText("Arrives at noon")
                .setAutoCancel(true).setContentIntent(activity("OPEN"))
                .addAction(button("Archive", broadcast("ARCHIVE"))).addAction(button("Track", activity("TRACK")));
    }

    private StatusBarNotification post(String pkg, Notification.Builder n) {
        return post(pkg, n.build());
    }

    /** Shows it under one key per app, in place of what was there. */
    private StatusBarNotification post(String pkg, Notification n) {
        StatusBarNotification sbn = new StatusBarNotification(pkg, pkg, 1, null, 10101, 1, 0, n,
                UserHandle.getUserHandleForUid(Process.myUid()), System.currentTimeMillis());
        listener.cancelNotification(sbn.getKey());
        shadowOf(listener).addActiveNotification(sbn);
        listener.onNotificationPosted(sbn);
        return sbn;
    }

    // ---- The agent

    private JSONObject call(String action, JSONObject params, long lease) throws Exception {
        return rpc.dispatch(action, params.put(RpcDispatcher.PARAM_CALLER_ID, AGENT),
                SystemClock.uptimeMillis() + 10_000, "test", lease);
    }

    private List<JSONObject> listed() throws Exception {
        JSONArray arr = call("get_notifications", new JSONObject(), NO_SCREEN).getJSONArray("notifications");
        List<JSONObject> out = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) out.add(arr.getJSONObject(i));
        return out;
    }

    @Test
    public void aTextAndroidKeptFromDroidPodIsMarked() throws Exception {
        Resources system = Resources.getSystem();
        String notice = system.getString(system.getIdentifier("redacted_notification_message", "string", "android"));
        post("com.example.chat", new Notification.Builder(app, "c").setContentTitle("Ann").setContentText("See you at noon"));
        post(SHOP, new Notification.Builder(app, "c").setContentTitle("Acme Shop").setContentText(notice)
                .addAction(button("", broadcast("COPY"))));
        JSONObject code = said(notice), chat = said("See you at noon");
        assertTrue(code.toString(), code.getBoolean("withheld"));
        assertFalse("a button without a title cannot be named", code.has("actions"));
        assertFalse(chat.toString(), chat.has("withheld"));

        post(SHOP, parcel("Parcel"));
        assertFalse("the next one of the same app is read as usual", said("Arrives at noon").has("withheld"));
        assertTrue("what came before keeps its mark", said(notice).getBoolean("withheld"));
    }

    /** Android 15 redacted the short text only; the long one, which the list shows, was left as it was. */
    @Test
    public void aLongTextThatWasLeftIsNotCalledWithheld() throws Exception {
        Resources system = Resources.getSystem();
        String notice = system.getString(system.getIdentifier("redacted_notification_message", "string", "android"));
        post(SHOP, new Notification.Builder(app, "c").setContentTitle("Acme Shop").setContentText(notice)
                .setStyle(new Notification.BigTextStyle().bigText("Your parcel is at the door")));
        assertFalse(said("Your parcel is at the door").has("withheld"));
    }

    /** What Android hands out instead of a chat message it withholds is built anew for every reading, with the time of it. */
    @Test
    public void aWithheldMessageCanStillBeOpened() throws Exception {
        Resources system = Resources.getSystem();
        String notice = system.getString(system.getIdentifier("redacted_notification_message", "string", "android"));
        StatusBarNotification sbn = post(SHOP, standIn(notice, 1_000));
        JSONObject item = said(notice);
        assertTrue(item.toString(), item.getBoolean("withheld"));

        sbn.getNotification().extras.putParcelableArray(Notification.EXTRA_MESSAGES,
                standIn(notice, 2_000).build().extras.getParcelableArray(Notification.EXTRA_MESSAGES));
        assertEquals(item.getString("notification_key"), said(notice).getString("notification_key"));
        assertEquals("sent", act(request(item.getString("notification_key"), "dismiss"), NO_SCREEN).getString("outcome"));
    }

    /** Counts how often Android's stand-in text is looked up, which is slow. */
    public static class Counting extends NotificationBridgeService {
        int lookups;

        @Override public Context createConfigurationContext(Configuration c) {
            lookups++;
            return super.createConfigurationContext(c);
        }
    }

    /** A script reads the list in a loop, with everything in it that is up. */
    @Test
    public void whatWasJudgedWhenItCameIsNotJudgedAtEveryReading() throws Exception {
        Counting counting = Robolectric.buildService(Counting.class).get();
        NotificationBridgeService.instance = listener = counting;
        StatusBarNotification sbn = post(SHOP, parcel("Parcel"));
        int before = counting.lookups;
        for (int i = 0; i < 3; i++) assertFalse(said("Arrives at noon").has("withheld"));
        assertEquals(before, counting.lookups);

        // Another text is there already, and the listener has not heard of it yet.
        Resources system = Resources.getSystem();
        String notice = system.getString(system.getIdentifier("redacted_notification_message", "string", "android"));
        sbn.getNotification().extras.putCharSequence(Notification.EXTRA_TEXT, notice);
        assertTrue(said(notice).getBoolean("withheld"));
    }

    private Notification.Builder standIn(String notice, long time) {
        Person nobody = new Person.Builder().setName("").build();
        return new Notification.Builder(app, "c").setContentTitle("Acme Shop").setContentText(notice)
                .setStyle(new Notification.MessagingStyle(nobody)
                        .addMessage(new Notification.MessagingStyle.Message(notice, time, nobody)));
    }

    private JSONObject said(String text) throws Exception {
        for (JSONObject n : listed()) if (text.equals(n.optString("text"))) return n;
        throw new AssertionError(text + " is not in " + listed());
    }

    /** The key phone_notifications gives for the newest one. */
    private String key() throws Exception {
        return listed().get(0).optString("notification_key");
    }

    private static JSONObject request(String key, String action) throws Exception {
        return new JSONObject().put("notification_key", key).put("action", action).put("settle", "none");
    }

    private static JSONObject press(String key, String button) throws Exception {
        return request(key, "button").put("button", button);
    }

    private JSONObject act(JSONObject params, long lease) throws Exception {
        return call("notification_action", params, lease);
    }

    private void refused(String code, JSONObject out) {
        assertEquals(out.toString(), code, out.optString("error_code"));
        assertEquals(out.toString(), "not_sent", out.optString("outcome"));
        assertNull("an app was opened", shadowOf(app).getNextStartedActivity());
        assertEquals("a button was pressed", 0, shadowOf(app).getBroadcastIntents().size());
    }

    private void opened(String name, JSONObject out) {
        assertEquals(out.toString(), "sent", out.optString("outcome"));
        Intent started = shadowOf(app).getNextStartedActivity();
        assertEquals(name, started == null ? null : started.getAction());
    }

    private int pressed(String name) {
        int n = 0;
        for (Intent i : shadowOf(app).getBroadcastIntents()) if (name.equals(i.getAction())) n++;
        return n;
    }

    private boolean active(StatusBarNotification sbn) {
        return listener.getActiveNotifications(new String[] {sbn.getKey()}).length > 0;
    }

    private void lockedWithPin() {
        KeyguardManager km = app.getSystemService(KeyguardManager.class);
        shadowOf(km).setKeyguardLocked(true);
        shadowOf(km).setIsDeviceSecure(true);
        shadowOf(km).setIsDeviceLocked(true);
    }

    // ---- Another client on the screen meanwhile

    private JSONObject as(String client, String action, JSONObject params, long lease) throws Exception {
        InputPauseGuard.begin(app);
        try {
            return rpc.dispatch(action, params.put(RpcDispatcher.PARAM_CALLER_ID, client),
                    SystemClock.uptimeMillis() + 10_000, client, lease);
        } finally {
            InputPauseGuard.end();
        }
    }

    /** The node_id of Send in a new tree of client; window is null for the whole screen. */
    private int reads(String client, String window) throws Exception {
        JSONArray nodes = as(client, "get_tree", new JSONObject().put("format", "json").put("settle", "none").put("window", window), NO_SCREEN)
                .getJSONObject("screen").getJSONArray("nodes");
        for (int i = 0; i < nodes.length(); i++) {
            if ("Send".equals(nodes.getJSONObject(i).optString("text"))) return nodes.getJSONObject(i).getInt("node_id");
        }
        throw new AssertionError(nodes.toString());
    }

    /** One client answers chats while another works in an app: that sends nothing to the screen, so it ends no tree of the other. */
    @Test
    public void whatAnotherClientDoesAwayFromTheScreenLeavesMyTreesAlone() throws Exception {
        Node send = Node.of("com.example.app", "Button", 10, 100, 150, 160).text("Send").click();
        shadowOf(send.info).setOnPerformActionListener((action, args) -> true);
        a.clear().app("App", Node.of("com.example.app", "FrameLayout", 0, 0, 320, 470).add(send));
        PendingIntent reply = from(SHOP, PendingIntent.getBroadcast(app, 7, new Intent("REPLY"), PendingIntent.FLAG_MUTABLE));
        int posts = 0;
        for (String window : new String[] {"com.example.app", null}) {
            for (String how : new String[] {"reply", "dismiss", "Archive", "Track"}) {
                for (String who : new String[] {"client_b", AGENT}) {
                    String what = how + " by " + who + ", window " + window;
                    ShadowSystemClock.advanceBy(Duration.ofSeconds(5));
                    int first = reads(AGENT, window);
                    post(SHOP, parcel("Parcel " + ++posts).addAction(new Notification.Action.Builder(null, "Reply", reply)
                            .addRemoteInput(new RemoteInput.Builder("text").build()).build()));
                    JSONObject n = as(who, "get_notifications", new JSONObject(), NO_SCREEN).getJSONArray("notifications").getJSONObject(0);
                    String key = n.getString("notification_key");
                    // Track opens a page of the shop, so it has the whole screen.
                    JSONObject out = how.equals("reply") ? as(who, "reply_notification", new JSONObject().put("reply_key", n.getString("reply_key")).put("message", "Yes " + posts), NO_SCREEN)
                            : as(who, "notification_action", how.equals("dismiss") ? request(key, how) : press(key, how), how.equals("Track") ? SCREEN : NO_SCREEN);
                    assertEquals(what + out, "sent", out.optString("outcome"));
                    boolean mine = who.equals(AGENT) || how.equals("Track");
                    assertEquals(what, mine, InputPauseGuard.inputWithin(2000, 9999, AGENT));
                    assertEquals(what, mine, InputPauseGuard.inputWithin(2000, -1, AGENT));
                    assertTrue(what, InputPauseGuard.inputWithin(2000, 9999, who));
                    assertTrue(what, InputPauseGuard.inputWithin(2000, -1, ""));
                    reads(AGENT, window);
                    JSONObject click = as(AGENT, "click", new JSONObject().put("node_id", first).put("window", window).put("settle", "none").put("return_tree", false), SCREEN);
                    assertEquals(what + click, mine ? "stale_node" : "", click.optString("error_code"));
                }
            }
        }
    }

    // ---- What is listed

    @Test
    public void listsButtonsAndAKeyOnlyForWhatIsShown() throws Exception {
        PendingIntent reply = PendingIntent.getBroadcast(app, 7, new Intent("REPLY"), PendingIntent.FLAG_MUTABLE);
        post(SHOP, parcel("Parcel 12").addAction(new Notification.Action.Builder(null, "Reply", reply)
                .addRemoteInput(new RemoteInput.Builder("text").build()).build()));
        JSONObject item = listed().get(0);
        assertEquals("[\"Archive\",\"Track\"]", item.getJSONArray("actions").toString());
        assertTrue(item.getBoolean("replyable"));
        assertFalse(item.has("ongoing") || item.has("group_summary"));
        assertTrue(item.has("notification_key"));

        // The entry of what the same notification said before stays as history, without a key.
        post(SHOP, parcel("Parcel 13").setGroup("g").setGroupSummary(true).setOngoing(true));
        List<JSONObject> both = listed();
        assertTrue(both.get(0).getBoolean("ongoing") && both.get(0).getBoolean("group_summary"));
        JSONObject before = both.get(1);
        assertEquals("Parcel 12", before.getString("title"));
        assertFalse(before.toString(), before.has("notification_key") || before.has("actions"));
    }

    /** A stopwatch: a layout of its own, neither title nor text, and posted again with every lap. */
    private Notification.Builder stopwatch(String... buttons) {
        Notification.Builder n = new Notification.Builder(app, "c").setOngoing(true)
                .setCustomContentView(new RemoteViews(app.getPackageName(), android.R.layout.simple_list_item_1));
        for (String b : buttons) n.addAction(button(b, broadcast(b)));
        return n;
    }

    @Test
    public void listsANotificationThatTheAppDrawsItself() throws Exception {
        Prefs.saveWebhook(app, "https://hooks.example.com/x", "", "");
        listener.cancelNotification(post("com.example.chat", parcel("Before")).getKey());
        for (int lap = 0; lap < 250; lap++) post(SHOP, stopwatch("Pause", "Lap"));
        List<JSONObject> all = listed();
        assertEquals("only what it is now, and what others said is still there: " + all, 2, all.size());
        JSONObject item = all.get(0);
        assertEquals(SHOP, item.getString("package"));
        assertTrue(item.toString(), item.getBoolean("custom_view") && item.getBoolean("ongoing") && item.getBoolean("active"));
        assertEquals("", item.getString("text"));
        assertFalse(item.toString(), item.has("title"));
        assertEquals("[\"Pause\",\"Lap\"]", item.getJSONArray("actions").toString());
        assertFalse("a mark for those without a text only", all.get(1).has("custom_view"));

        // The key read before the last lap still presses the button.
        post(SHOP, stopwatch("Pause", "Lap"));
        assertEquals("sent", act(press(item.getString("notification_key"), "Pause"), NO_SCREEN).optString("outcome"));
        assertEquals(1, pressed("Pause"));

        java.util.Map<String, String> pushed =
                org.robolectric.util.ReflectionHelpers.getStaticField(NotificationBridgeService.class, "pushed");
        assertTrue("a webhook gets what has something to say", pushed.keySet().toString().contains("com.example.chat"));
        assertFalse("and no empty ones", pushed.keySet().toString().contains(SHOP));

        // What it said before it went quiet stays in the history.
        post(SHOP, parcel("Time is up"));
        post(SHOP, stopwatch("Pause"));
        List<String> titles = new ArrayList<>();
        for (JSONObject n : listed()) titles.add(n.optString("title"));
        assertEquals("[, Time is up, Before]", titles.toString());
    }

    @Test
    public void leavesOutWhatHasNothingToShowOrPress() throws Exception {
        // The head of a group, and one that is empty.
        post(SHOP, stopwatch("Pause").setGroup("g").setGroupSummary(true));
        assertTrue(listed().toString(), listed().isEmpty());
        post(SHOP, new Notification.Builder(app, "c"));
        assertTrue(listed().toString(), listed().isEmpty());
        post(BANK, stopwatch("Pay"));
        assertTrue("a protected app", listed().isEmpty());

        // Buttons alone are enough, in Android's own layout.
        post(SHOP, new Notification.Builder(app, "c").addAction(button("Archive", broadcast("ARCHIVE"))));
        assertEquals("[\"Archive\"]", listed().get(0).getJSONArray("actions").toString());
        assertFalse(listed().get(0).has("custom_view"));
    }

    /** Nobody can tell from such a notification that it is about something else now. */
    @Test
    public void aNewPostOfABlankOneIsAnotherNotification() throws Exception {
        long now = System.currentTimeMillis();
        StatusBarNotification[] posts = new StatusBarNotification[2];
        for (int i = 0; i < 2; i++) {
            posts[i] = new StatusBarNotification(SHOP, SHOP, 1, null, 10101, 1, 0,
                    stopwatch("Pay").setOngoing(false).build(), UserHandle.getUserHandleForUid(Process.myUid()), now + i);
        }
        shadowOf(listener).addActiveNotification(posts[0]);
        listener.onNotificationPosted(posts[0]);
        String key = key();
        listener.cancelNotification(posts[0].getKey());
        shadowOf(listener).addActiveNotification(posts[1]);
        listener.onNotificationPosted(posts[1]);
        refused("notification_changed", act(press(key, "Pay"), NO_SCREEN));
        assertEquals("sent", act(press(key(), "Pay"), NO_SCREEN).optString("outcome"));
    }

    /** Nor to whom a reply would go, unless it names the conversation. */
    @Test
    public void aReplyNeverGoesToTheNextPostOfABlankOne() throws Exception {
        PendingIntent reply = PendingIntent.getBroadcast(app, 7, new Intent("REPLY"), PendingIntent.FLAG_MUTABLE);
        for (boolean named : new boolean[] {false, true}) {
            String key = null;
            for (int i = 0; i < 2; i++) {
                Notification.Builder n = new Notification.Builder(app, "c").addAction(
                        new Notification.Action.Builder(null, "Reply", reply)
                                .addRemoteInput(new RemoteInput.Builder("text").build()).build());
                if (named) n.setShortcutId("ada");
                StatusBarNotification sbn = new StatusBarNotification(SHOP, SHOP, 1, null, 10101, 1, 0, n.build(),
                        UserHandle.getUserHandleForUid(Process.myUid()), 1_000_000L + i);
                listener.cancelNotification(sbn.getKey());
                shadowOf(listener).addActiveNotification(sbn);
                listener.onNotificationPosted(sbn);
                if (key == null) key = listed().get(0).getString("reply_key");
            }
            JSONObject out = call("reply_notification", new JSONObject().put("reply_key", key)
                    .put("message", "On my way"), NO_SCREEN);
            if (named) {
                assertEquals(out.toString(), "sent", out.optString("outcome"));
                assertEquals(1, pressed("REPLY"));
            } else {
                refused("notification_changed", out);
            }
        }
    }

    // ---- What is sent

    @Test
    public void opensDismissesAndPresses() throws Exception {
        StatusBarNotification sbn = post(SHOP, parcel("Parcel 12"));
        JSONObject out = act(press(key(), "Archive"), NO_SCREEN);
        assertEquals(out.toString(), "sent", out.optString("outcome"));
        assertEquals(SHOP, out.optString("package"));
        assertFalse("nothing changed in the shade", out.getBoolean("app_acknowledged"));
        assertEquals(1, pressed("ARCHIVE"));
        assertNull(shadowOf(app).getNextStartedActivity());

        opened("TRACK", act(press(key(), "Track"), SCREEN));
        assertTrue("a button leaves the notification to the app", active(sbn));
        opened("OPEN", act(request(key(), "open"), SCREEN));
        assertFalse("as after a tap", active(sbn));

        sbn = post(SHOP, parcel("Parcel 12").setAutoCancel(false));
        opened("OPEN", act(request(key(), "open"), SCREEN));
        assertTrue(active(sbn));
        out = act(request(key(), "dismiss"), NO_SCREEN);
        assertEquals(out.toString(), "sent", out.optString("outcome"));
        assertTrue(out.toString(), out.getBoolean("dismissed"));
        assertFalse(active(sbn));
        assertEquals("notification_gone",
                act(request(sbn.getKey() + "~0123456789abcdef", "dismiss"), NO_SCREEN).optString("error_code"));
    }

    @Test
    public void openingClosesTheShadeItWouldHideUnder() throws Exception {
        post(SHOP, parcel("Parcel 12").setAutoCancel(false));
        opened("OPEN", act(request(key(), "open"), SCREEN));
        List<Integer> done = shadowOf(a.service).getGlobalActionsPerformed();
        assertTrue(done.toString(), done.isEmpty());
        a.clear();
        a.app("Shade", Node.of(PhoneAccessibilityService.SYSTEM_UI, "View", 0, 0, 320, 470));
        opened("OPEN", act(request(key(), "open"), SCREEN));
        assertEquals("[" + AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE + "]", done.toString());
    }

    @Test
    public void saysWhenItNeedsTheScreen() throws Exception {
        post(SHOP, parcel("Parcel 12"));
        refused("needs_screen", act(request(key(), "open"), NO_SCREEN));
        refused("needs_screen", act(press(key(), "Track"), NO_SCREEN));
        // What stays in the shade runs beside another client's input and leaves its screen alone.
        InputLocks locks = org.robolectric.util.ReflectionHelpers.getStaticField(RpcDispatcher.class, "inputLocks");
        assertTrue(locks.tryWindow(5, "click", "client_b").ok);
        try {
            refused("busy", act(request(key(), "open"), SCREEN));
            assertEquals("sent", act(press(key(), "Archive"), NO_SCREEN).optString("outcome"));
        } finally {
            locks.releaseWindow(5);
        }
        JSONArray last = call("status", new JSONObject(), NO_SCREEN).getJSONArray("last_actions");
        JSONObject entry = last.getJSONObject(last.length() - 1);
        assertEquals("phone_notification_action", entry.getString("tool"));
        assertEquals("the title of a button is the app's text", "button -> " + SHOP, entry.getString("summary"));
    }

    private JSONObject replyLater(String key, String message, java.util.concurrent.CountDownLatch go) {
        try {
            go.await();
            return call("reply_notification", new JSONObject().put("reply_key", key).put("message", message), NO_SCREEN);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    /** A reply waits for the app to react. It keeps no other agent waiting, and is not mixed up with another reply. */
    @Test
    public void repliesAndFilesRunBesideEverythingElse() throws Exception {
        PendingIntent send = broadcast("REPLY");
        String[] keys = new String[2];
        StatusBarNotification[] posted = new StatusBarNotification[2];
        for (int i = 0; i < 2; i++) {
            posted[i] = post("com.example.chat" + i, new Notification.Builder(app, "c").setContentTitle("Ann " + i)
                    .setContentText("Coming?").addAction(new Notification.Action.Builder(null, "Reply", send)
                            .addRemoteInput(new android.app.RemoteInput.Builder("text").build()).build()));
            for (JSONObject n : listed()) if (n.optString("title").equals("Ann " + i)) keys[i] = n.getString("reply_key");
        }
        InputLocks locks = org.robolectric.util.ReflectionHelpers.getStaticField(RpcDispatcher.class, "inputLocks");
        NotificationActions actions = org.robolectric.util.ReflectionHelpers.getField(listener, "actions");
        assertTrue(locks.tryGlobal("click", "client_b").ok);
        java.util.concurrent.ExecutorService agents = java.util.concurrent.Executors.newFixedThreadPool(3);
        try {
            java.util.concurrent.CountDownLatch go = new java.util.concurrent.CountDownLatch(1);
            List<java.util.concurrent.Future<JSONObject>> replies = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                String key = keys[i];
                replies.add(agents.submit(() -> replyLater(key, "Yes", go)));
            }
            java.util.concurrent.Future<JSONObject> twice = agents.submit(() -> replyLater(keys[0], "Yes", go));
            go.countDown();
            long end = System.currentTimeMillis() + 5000;
            while (actions.acks.size() < 2 && System.currentTimeMillis() < end) Thread.sleep(2);
            JSONObject file = call("files", new JSONObject().put("action", "write").put("filename", "a.txt")
                    .put("mime_type", "text/plain").put("text", "hello"), NO_SCREEN);
            assertNotEquals(file.toString(), "busy", file.optString("error_code"));
            listener.onNotificationRemoved(posted[1]);
            JSONObject second = replies.get(1).get();
            assertEquals(second.toString(), "sent", second.optString("outcome"));
            assertTrue(second.toString(), second.getBoolean("app_acknowledged"));
            JSONObject first = replies.get(0).get(), again = twice.get();
            // Which of the two equal ones came first is open; only one of them went out, and no app reacted to it.
            assertEquals(1, ("sent".equals(first.optString("outcome")) ? 1 : 0) + ("sent".equals(again.optString("outcome")) ? 1 : 0));
            JSONObject out = "sent".equals(first.optString("outcome")) ? first : again, not = out == first ? again : first;
            assertFalse(out.toString(), out.getBoolean("app_acknowledged"));
            assertEquals("duplicate_suspected", not.optString("error_code"));
        } finally {
            locks.releaseGlobal();
            agents.shutdownNow();
        }
    }

    /** Before Android 12 nothing tells what a button starts, so each one counts as opening an app. */
    @Test @Config(sdk = {28, 30})
    public void onOldAndroidEveryButtonNeedsTheScreen() throws Exception {
        post(SHOP, parcel("Parcel 12"));
        refused("needs_screen", act(press(key(), "Archive"), NO_SCREEN));
        assertEquals("sent", act(press(key(), "Archive"), SCREEN).optString("outcome"));
        assertEquals(1, pressed("ARCHIVE"));
        lockedWithPin();
        assertEquals("device_locked", act(press(key(), "Archive"), SCREEN).optString("error_code"));
        assertTrue(act(request(key(), "dismiss"), NO_SCREEN).getBoolean("dismissed"));
    }

    @Test
    public void aRepeatedCallPressesOnce() throws Exception {
        post(SHOP, parcel("Parcel 12"));
        String key = key();
        JSONObject first = act(press(key, "Archive").put("operation_id", "op-1"), NO_SCREEN);
        assertFalse(first.has("duplicate_operation"));
        JSONObject again = act(press(key, "Archive").put("operation_id", "op-1"), NO_SCREEN);
        assertEquals("sent", again.optString("outcome"));
        assertTrue(again.optBoolean("duplicate_operation"));
        assertEquals(1, pressed("ARCHIVE"));
        assertEquals("operation_id_conflict",
                act(request(key, "dismiss").put("operation_id", "op-1"), NO_SCREEN).optString("error_code"));

        // Refused calls did nothing, so the id is still free. A repeat brings no old screen.
        assertEquals("needs_screen",
                act(request(key, "open").put("operation_id", "op-2"), NO_SCREEN).optString("error_code"));
        assertTrue(act(request(key, "open").put("operation_id", "op-2"), SCREEN).has("screen"));
        JSONObject opened = act(request(key, "open").put("operation_id", "op-2"), SCREEN);
        assertTrue(opened.toString(), opened.optBoolean("duplicate_operation") && !opened.has("screen"));
    }

    /** The process ends and starts again; only what was saved is left. */
    private void restart() {
        NotificationBridgeService.restartOperationsForTest();
    }

    private String saved() {
        return app.getSharedPreferences("operations", Context.MODE_PRIVATE).getAll().toString();
    }

    @Test
    public void aRepeatedCallPressesOnceAlsoAfterARestart() throws Exception {
        post(SHOP, parcel("Parcel 12"));
        String key = key();
        assertEquals("sent", act(press(key, "Archive").put("operation_id", "op-1"), NO_SCREEN).optString("outcome"));
        assertEquals("needs_screen",
                act(request(key, "open").put("operation_id", "op-2"), NO_SCREEN).optString("error_code"));
        restart();
        JSONObject again = act(press(key, "Archive").put("operation_id", "op-1"), NO_SCREEN);
        assertEquals(again.toString(), "sent", again.optString("outcome"));
        assertTrue(again.toString(), again.optBoolean("duplicate_operation") && SHOP.equals(again.optString("package")));
        assertFalse(again.toString(), again.optBoolean("app_acknowledged", true));
        assertEquals(1, pressed("ARCHIVE"));
        assertEquals("operation_id_conflict",
                act(press(key, "Track").put("operation_id", "op-1"), SCREEN).optString("error_code"));
        opened("OPEN", act(request(key, "open").put("operation_id", "op-2"), SCREEN));
        assertFalse(saved(), saved().contains("Archive") || saved().contains("Parcel") || saved().contains("op-1"));
    }

    /** The shade closes, the app of the notification comes up and answers nothing: the call has sent all the same. */
    @Test
    @Config(shadows = {SlowApps.Window.class, SlowApps.View.class, SlowApps.Service.class})
    public void anAppThatHangsWhenItOpensIsNotOpenedAgain() throws Exception {
        for (String button : new String[] {null, "Track"}) {
            SlowApps.reset();
            post(SHOP, parcel("Parcel 12").setAutoCancel(false));
            String key = key(), call = (button == null ? request(key, "open") : press(key, button))
                    .put("operation_id", "op-" + button).toString();

            // The app in front hangs before anything is sent: the id is still free.
            a.clear().app("App", Node.of("com.example.app", "View", 0, 0, 320, 470));
            SlowApps.takes("com.example.app", SlowApps.NEVER);
            refused("app_slow", act(new JSONObject(call), SCREEN));

            a.clear().app("Shade", Node.of(PhoneAccessibilityService.SYSTEM_UI, "View", 0, 0, 320, 470));
            SlowApps.onGlobalAction(() -> {
                a.clear().app("Shop", Node.of(SHOP, "View", 0, 0, 320, 470));
                SlowApps.takes(SHOP, SlowApps.NEVER);
            });
            JSONObject first = act(new JSONObject(call), SCREEN);
            assertEquals(first.toString(), "app_slow", first.optString("screen_unread"));
            opened(button == null ? "OPEN" : "TRACK", first);
            // As long as it hangs, a repeat may not get as far as the answer.
            act(new JSONObject(call), SCREEN);
            assertNull(shadowOf(app).getNextStartedActivity());
            SlowApps.takes(SHOP, 0);
            for (boolean restarted : new boolean[] {false, true}) {
                if (restarted) restart();
                JSONObject again = act(new JSONObject(call), SCREEN);
                assertEquals(again.toString(), "sent", again.optString("outcome"));
                assertTrue(again.toString(), again.optBoolean("duplicate_operation"));
                assertNull(shadowOf(app).getNextStartedActivity());
            }
        }
    }

    /** Something went out, and then the call broke off without an answer, or what was saved of it cannot be read. */
    @Test
    public void whatNobodyKnowsTheResultOfIsNotSentAgain() throws Exception {
        JSONObject p = new JSONObject().put("operation_id", "op-1");
        Ask.begin(SystemClock.uptimeMillis() + 10_000);
        try {
            NotificationBridgeService.once(listener, p, AGENT, "print", () -> {
                InputPauseGuard.beforeInput(app);
                throw new Ask.AppSlow(1);
            });
            throw new AssertionError("it hides the fault");
        } catch (Ask.AppSlow expected) {
            // RpcDispatcher answers unknown.
        } finally {
            Ask.end();
        }
        for (boolean restarted : new boolean[] {false, true}) {
            if (restarted) restart();
            try {
                NotificationBridgeService.once(listener, p, AGENT, "print", () -> {
                    throw new AssertionError("sent again");
                });
                throw new AssertionError("no result is known");
            } catch (BridgeException e) {
                assertEquals("bridge_interrupted", e.code);
                assertEquals(BridgeException.UNKNOWN, e.outcome);
            }
        }

        post(SHOP, parcel("Parcel 12"));
        String call = press(key(), "Archive").put("operation_id", "op-2").toString();
        assertEquals("sent", act(new JSONObject(call), NO_SCREEN).optString("outcome"));
        android.content.SharedPreferences saved = app.getSharedPreferences("operations", Context.MODE_PRIVATE);
        for (String k : saved.getAll().keySet()) {
            String v = saved.getString(k, "");
            if (v.contains("{")) saved.edit().putString(k, v.substring(0, v.indexOf('{') + 5)).commit();
        }
        restart();
        JSONObject again = act(new JSONObject(call), NO_SCREEN);
        assertEquals(again.toString(), "bridge_interrupted", again.optString("error_code"));
        assertEquals(again.toString(), "unknown", again.optString("outcome"));
        assertEquals(1, pressed("ARCHIVE"));
    }

    @Test
    public void aReplyThatARestartCutOffIsNotSentAgain() throws Exception {
        PendingIntent reply = from(SHOP, PendingIntent.getBroadcast(app, 7, new Intent("REPLY"), PendingIntent.FLAG_MUTABLE));
        post(SHOP, new Notification.Builder(app, "c").setContentTitle("Ann Lee").setSubText("Family").setContentText("Lunch?")
                .addAction(new Notification.Action.Builder(null, "Reply", reply)
                        .addRemoteInput(new RemoteInput.Builder("text").build()).build()));
        String key = listed().get(0).getString("reply_key");
        String request = new JSONObject().put("reply_key", key).put("message", "At noon").put("operation_id", "op-1").toString();
        JSONObject[] first = new JSONObject[1];
        Thread call = new Thread(() -> {
            try {
                first[0] = call("reply_notification", new JSONObject(request), NO_SCREEN);
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        });
        call.start();
        // It is out and waits for the app to say so.
        while (call.isAlive() && pressed("REPLY") == 0) Thread.sleep(5);
        restart();
        for (int i = 0; i < 2; i++) {
            JSONObject again = call("reply_notification", new JSONObject(request), NO_SCREEN);
            assertEquals(again.toString(), "unknown", again.optString("outcome"));
            assertEquals("bridge_interrupted", again.optString("error_code"));
            assertTrue(again.toString(), again.getString("hint").contains("new operation_id"));
        }
        call.join();
        assertEquals("sent", first[0].optString("outcome"));
        assertEquals("Ann Lee", first[0].optString("title"));
        assertEquals(1, pressed("REPLY"));

        restart();
        JSONObject done = call("reply_notification", new JSONObject(request), NO_SCREEN);
        assertTrue(done.toString(), done.optBoolean("duplicate_operation") && "sent".equals(done.optString("outcome")));
        assertFalse(done.toString(), done.has("title"));
        assertEquals(1, pressed("REPLY"));
        for (String secret : new String[] {"At noon", "Ann Lee", "Family", "Lunch", key, "op-1", AGENT}) {
            assertFalse(saved(), saved().contains(secret));
        }
        assertEquals("sent", call("reply_notification",
                new JSONObject(request).put("operation_id", "op-2").put("allow_duplicate", true), NO_SCREEN).optString("outcome"));
        assertEquals(2, pressed("REPLY"));
    }

    // ---- What is refused

    @Test
    public void nothingIsPressedOnAnotherNotification() throws Exception {
        post(SHOP, parcel("Parcel 12"));
        String key = key();
        // The app reuses its key: another parcel, then other words, then another button.
        post(SHOP, parcel("Parcel 13"));
        for (JSONObject call : new JSONObject[] {press(key, "Archive"), request(key, "dismiss"), request(key, "open")}) {
            JSONObject out = act(call, SCREEN);
            refused("notification_changed", out);
            assertEquals("Parcel 13", out.getString("current_title"));
        }
        post(SHOP, parcel("Parcel 12").setContentText("Pay 40 for customs"));
        refused("notification_changed", act(press(key, "Archive"), NO_SCREEN));
        assertNotEquals(key, key());

        post(SHOP, parcel("Parcel 12").setActions(button("Archive all", broadcast("ARCHIVE"))));
        assertEquals("the same words", key, key());
        JSONObject out = act(press(key, "Archive"), NO_SCREEN);
        refused("button_not_found", out);
        assertEquals("[\"Archive all\"]", out.getJSONArray("actions").toString());
        post(SHOP, parcel("Parcel 12").addAction(button("Archive", broadcast("DELETE"))));
        refused("button_not_found", act(press(key, "Archive"), NO_SCREEN));
        refused("notification_gone", act(request("no key", "dismiss"), NO_SCREEN));
    }

    @Test
    public void aRunningOneStaysAndKeepsItsKeyWhileItCounts() throws Exception {
        post(SHOP, parcel("Download").setOngoing(true).setContentText("10%").setContentIntent(null));
        String key = key();
        post(SHOP, parcel("Download").setOngoing(true).setContentText("50%").setContentIntent(null));
        refused("not_dismissable", act(request(key, "dismiss"), NO_SCREEN));
        refused("not_openable", act(request(key, "open"), SCREEN));
        assertEquals("sent", act(press(key, "Archive"), NO_SCREEN).optString("outcome"));
    }

    @Test
    public void protectedAppsAndDroidPodItselfAreLeftAlone() throws Exception {
        StatusBarNotification bank = post(BANK, parcel("New sign-in"));
        assertTrue(listed().isEmpty());
        String key = NotificationActions.key(bank);
        for (String action : new String[] {"open", "dismiss"}) refused("blocked_app", act(request(key, action), SCREEN));
        refused("blocked_app", act(press(key, "Archive"), NO_SCREEN));

        // The way into a protected app from another app's notification.
        post(SHOP, parcel("Pay").setContentIntent(from(BANK, activity("PAY"))));
        refused("blocked_app", act(request(key(), "open"), SCREEN));

        // One read before the owner protected the app.
        post(SHOP, parcel("Parcel 12"));
        key = key();
        Prefs.saveSensitiveApps(app, Prefs.sensitiveApps(app).protect(SHOP));
        JSONObject out = act(press(key, "Archive"), NO_SCREEN);
        refused("blocked_app", out);
        assertFalse(out.toString(), out.toString().contains("Parcel") || out.has("actions"));

        StatusBarNotification own = post(BridgeService.PACKAGE, parcel("Update ready"));
        for (String action : new String[] {"open", "dismiss"}) {
            refused("protected_ui", act(request(NotificationActions.key(own), action), SCREEN));
        }
    }

    @Test
    public void aLockedPhoneOpensNothing() throws Exception {
        PendingIntent pay = broadcast("PAY");
        StatusBarNotification sbn = post(SHOP, parcel("Parcel 12").addAction(
                new Notification.Action.Builder(null, "Pay", pay).setAuthenticationRequired(true).build()));
        String key = key();
        lockedWithPin();
        for (long lease : new long[] {NO_SCREEN, SCREEN}) {
            refused("device_locked", act(request(key, "open"), lease));
            refused("device_locked", act(press(key, "Track"), lease));
            JSONObject out = act(press(key, "Pay"), lease);
            refused("device_locked", out);
            assertTrue(out.getBoolean("credential_required"));
        }
        assertEquals("sent", act(press(key, "Archive"), NO_SCREEN).optString("outcome"));
        assertTrue(act(request(key, "dismiss"), NO_SCREEN).getBoolean("dismissed"));
        assertFalse(active(sbn));

        // Unlocked, the same button is pressed.
        shadowOf(app.getSystemService(KeyguardManager.class)).setKeyguardLocked(false);
        shadowOf(app.getSystemService(KeyguardManager.class)).setIsDeviceLocked(false);
        post(SHOP, parcel("Parcel 12").addAction(
                new Notification.Action.Builder(null, "Pay", pay).setAuthenticationRequired(true).build()));
        assertEquals("sent", act(press(key(), "Pay"), NO_SCREEN).optString("outcome"));
        assertEquals(1, pressed("PAY"));
    }

    @Test
    public void openingLeavesTheLockScreenAndADarkScreenToWake() throws Exception {
        post(SHOP, parcel("Parcel 12"));
        KeyguardManager km = app.getSystemService(KeyguardManager.class);
        shadowOf(km).setKeyguardLocked(true);
        JSONObject out = act(request(key(), "open"), SCREEN);
        refused("device_locked", out);
        assertFalse(out.getBoolean("credential_required"));
        shadowOf(km).setKeyguardLocked(false);
        shadowOf(app.getSystemService(PowerManager.class)).setIsInteractive(false);
        refused("screen_off", act(request(key(), "open"), SCREEN));
        assertEquals("sent", act(press(key(), "Archive"), NO_SCREEN).optString("outcome"));
    }

    @Test
    public void aPauseStopsIt() throws Exception {
        StatusBarNotification sbn = post(SHOP, parcel("Parcel 12"));
        String key = key();
        InputPauseGuard.setPaused(app, true);
        refused("paused", act(request(key, "dismiss"), NO_SCREEN));
        refused("paused", act(request(key, "open"), SCREEN));
        assertTrue(active(sbn));
        InputPauseGuard.setPaused(app, false);

        // Paused while the call was already looking at the notification, and resumed at once.
        listener.cancelNotification(sbn.getKey());
        shadowOf(listener).addActiveNotification(new StatusBarNotification(SHOP, SHOP, 1, null, 10101, 1, 0,
                sbn.getNotification(), UserHandle.getUserHandleForUid(Process.myUid()), sbn.getPostTime()) {
            @Override
            public Notification getNotification() {
                InputPauseGuard.setPaused(app, true);
                InputPauseGuard.setPaused(app, false);
                return super.getNotification();
            }
        });
        refused("paused", act(press(key, "Archive"), NO_SCREEN));
        refused("paused", act(request(key, "dismiss"), NO_SCREEN));
        refused("paused", act(request(key, "open"), SCREEN));
        assertTrue(active(sbn));
    }

    @Test
    public void badArgumentsSendNothing() throws Exception {
        post(SHOP, parcel("Parcel 12"));
        String key = key();
        refused("invalid_args", act(request(key, "button"), NO_SCREEN));
        refused("invalid_args", act(request(key, "dismiss").put("button", "Archive"), NO_SCREEN));
        refused("invalid_args", act(request(key, "press"), NO_SCREEN));
        refused("invalid_args", act(request("", "dismiss"), NO_SCREEN));
        refused("invalid_args", act(request(key, "dismiss").put("force", true), NO_SCREEN));
        TestApp.allow(true, false, false, true);
        refused("notification_listener_disabled", act(request(key, "dismiss"), NO_SCREEN));
    }
}
