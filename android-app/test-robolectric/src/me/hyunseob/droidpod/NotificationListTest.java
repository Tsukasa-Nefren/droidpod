package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.app.Notification;
import android.app.PendingIntent;
import android.app.Person;
import android.app.RemoteInput;
import android.content.Intent;
import android.content.res.Resources;
import android.os.Process;
import android.os.SystemClock;
import android.os.UserHandle;
import android.service.notification.StatusBarNotification;
import android.widget.RemoteViews;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.util.ReflectionHelpers;

/** phone_notifications: what somebody wrote stands first and stays there, whatever else is posted and however often it is read. */
@RunWith(RobolectricTestRunner.class)
public class NotificationListTest {
    private static final String CHAT = "com.example.chat", SHOP = "com.example.shop", BANK = "com.x8bit.bitwarden";
    /** When the first notification of a test was posted. */
    private static final long T = 1_797_000_000_000L;

    private Application app;
    private NotificationBridgeService listener;
    private RpcDispatcher rpc;

    @Before
    public void phoneWithNotificationAccess() {
        TestApp.reset();
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, BANK).commit();
        TestApp.allow(true, false, true, true);
        app = TestApp.app();
        listener = NotificationBridgeService.instance;
        rpc = new RpcDispatcher(app);
    }

    // ---- The apps that post

    private static StatusBarNotification of(String pkg, int id, long at, Notification n) {
        return new StatusBarNotification(pkg, pkg, id, null, 10101, 1, 0, n,
                UserHandle.getUserHandleForUid(Process.myUid()), at);
    }

    /** In the shade; the listener has not heard of it. */
    private StatusBarNotification up(String pkg, int id, long at, Notification.Builder n) {
        StatusBarNotification sbn = of(pkg, id, at, n.build());
        shadowOf(listener).addActiveNotification(sbn);
        return sbn;
    }

    /** In place of what was there under the same key. */
    private StatusBarNotification post(String pkg, int id, long at, Notification.Builder n) {
        listener.cancelNotification(of(pkg, id, at, n.build()).getKey());
        StatusBarNotification sbn = up(pkg, id, at, n);
        listener.onNotificationPosted(sbn);
        return sbn;
    }

    private void dismiss(StatusBarNotification sbn) {
        listener.cancelNotification(sbn.getKey());
        listener.onNotificationRemoved(sbn);
    }

    private Notification.Builder plain(String title, String text) {
        return new Notification.Builder(app, "c").setContentTitle(title).setContentText(text);
    }

    private Notification.Action reply() {
        PendingIntent send = PendingIntent.getBroadcast(app, 7, new Intent("REPLY"), PendingIntent.FLAG_MUTABLE);
        return new Notification.Action.Builder(null, "Reply", send).addRemoteInput(new RemoteInput.Builder("text").build()).build();
    }

    /** One chat as messengers show it. Each message is "sender|text|time"; without a sender it is the owner's. */
    private Notification.Builder chat(String... messages) {
        Notification.MessagingStyle style = new Notification.MessagingStyle(new Person.Builder().setName("You").build());
        for (String m : messages) {
            String[] p = m.split("\\|");
            style.addMessage(p[1], Long.parseLong(p[2]), p[0].isEmpty() ? null : new Person.Builder().setName(p[0]).build());
        }
        return new Notification.Builder(app, "c").setStyle(style).addAction(reply());
    }

    private Notification.Builder download(int percent) {
        return plain("film.mp4", percent + "%").setProgress(100, percent, false);
    }

    private Notification.Builder stopwatch() {
        return new Notification.Builder(app, "c").setOngoing(true)
                .setCustomContentView(new RemoteViews(app.getPackageName(), android.R.layout.simple_list_item_1));
    }

    // ---- The agent

    private JSONObject call(String action, JSONObject params, String client) throws Exception {
        return rpc.dispatch(action, params.put(RpcDispatcher.PARAM_CALLER_ID, client), SystemClock.uptimeMillis() + 10_000, "test", 0);
    }

    private JSONObject list(int limit) throws Exception {
        return call("get_notifications", new JSONObject().put("limit", limit), "client_a");
    }

    private static List<JSONObject> items(JSONObject answer) throws Exception {
        JSONArray arr = answer.getJSONArray("notifications");
        assertEquals(arr.length(), answer.getInt("count"));
        List<JSONObject> out = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) out.add(arr.getJSONObject(i));
        return out;
    }

    private static List<String> texts(JSONObject answer) throws Exception {
        List<String> out = new ArrayList<>();
        for (JSONObject n : items(answer)) out.add(n.getString("text"));
        return out;
    }

    private int historySize() {
        return ReflectionHelpers.<List<?>>getField(listener, "history").size();
    }

    // ---- Reading the list

    @Test
    public void aMessageStaysFirstHoweverOftenTheListIsRead() throws Exception {
        for (int i = 0; i < 40; i++) post(SHOP, i, T + i, plain("Parcel " + i, "Arrives"));
        post(CHAT, 1, T + 60_000, chat("Lea|Can you pick up the key?|" + (T + 59_000)));
        for (int call = 0; call < 50; call++) {
            JSONObject first = items(list(3)).get(0);
            assertEquals("call " + call, "Can you pick up the key?", first.getString("text"));
            assertTrue(first.toString(), first.getBoolean("active") && first.getBoolean("replyable"));
        }
        assertEquals("nothing is stored twice", 41, historySize());
        assertEquals(38, list(3).getInt("more"));
        assertFalse("all of them are there", list(41).has("more"));
        for (JSONObject only : new JSONObject[] {new JSONObject().put("only_replyable", true), new JSONObject().put("package_filter", "chat")}) {
            JSONObject answer = call("get_notifications", only.put("limit", 1), "client_a");
            assertEquals("[Can you pick up the key?]", texts(answer).toString());
            assertFalse("the others do not match: " + answer, answer.has("more"));
        }
    }

    /** They were up before Android connected the listener, which gives them in an order of its own. */
    @Test
    public void whatTheReadingFindsIsSortedByWhenItWasPosted() throws Exception {
        post(CHAT, 1, T + 60_000, plain("Lea", "Coming?").addAction(reply()));
        for (int i : new int[] {4, 2, 9, 1}) up(SHOP, i, T + i, plain("Parcel", "No " + i));
        for (int call = 0; call < 3; call++) assertEquals("[Coming?, No 9, No 4, No 2, No 1]", texts(list(30)).toString());
    }

    @Test
    public void aMessageThatIsUpIsNeverDropped() throws Exception {
        StatusBarNotification read = post(CHAT, 2, T, chat("Ann|Old news|" + T));
        post(CHAT, 1, T + 1, chat("Lea|Can you pick up the key?|" + (T + 1)));
        dismiss(read);
        // One app writes and writes; each text could be somebody's.
        for (int i = 0; i < 300; i++) post(SHOP, 1, T + 10 + i, plain("Chat", "Line " + i));
        assertTrue(texts(call("get_notifications", new JSONObject().put("package_filter", "chat"), "client_a")).contains("Can you pick up the key?"));
        assertFalse("what was dismissed makes room first", texts(call("get_notifications",
                new JSONObject().put("package_filter", "chat"), "client_a")).contains("Old news"));
        assertEquals(200, historySize());

        // More are up than the history keeps.
        for (int i = 0; i < 230; i++) post("com.example.a" + i / 40, i, T + 1000 + i, plain("Title " + i, "Text " + i));
        for (int call = 0; call < 5; call++) {
            JSONObject all = list(100);
            assertEquals("Text 229", texts(all).get(0));
            assertEquals("230, the chat and the last line", 132, all.getInt("more"));
        }
        assertEquals("[Can you pick up the key?]", texts(call("get_notifications", new JSONObject().put("only_replyable", true), "client_a")).toString());
    }

    @Test
    public void whatRunsIsListedOnce() throws Exception {
        StatusBarNotification dismissed = post(CHAT, 2, T, chat("Ann|See you at noon|" + T));
        dismiss(dismissed);
        long at = T;
        for (int i = 0; i < 300; i++) {
            post(SHOP, 1, at += 100, download(i / 3));
            post("com.example.maps", 1, at += 1, plain(300 - i + " m", "Turn left").setOngoing(true));
            post("com.example.clock", 1, at += 1, stopwatch());
            if (i == 150) post(CHAT, 1, at, chat("Lea|Coming?|" + at));
            if (i % 10 == 0) list(3);
        }
        JSONObject answer = list(30);
        assertEquals("what runs stays where it began, behind the message, and all of it once", "[Coming?, , Turn left, 99%, See you at noon]",
                texts(answer).toString());
        assertEquals("1 m", items(answer).get(2).getString("title"));
        for (int i = 0; i < 4; i++) assertTrue(items(answer).get(i).getBoolean("active"));
        assertEquals("Coming?", texts(list(1)).get(0));
        assertEquals("when it began", T + 100, items(answer).get(3).getLong("posted_at"));

        // The end of it is news, and so is the next one after it was gone.
        StatusBarNotification done = post(SHOP, 1, at += 100, plain("film.mp4", "Download complete"));
        assertEquals("Download complete", texts(list(1)).get(0));
        dismiss(done);
        StatusBarNotification call = post("com.example.phone", 1, at += 100, plain("Ann", "Incoming call").setOngoing(true));
        dismiss(call);
        post("com.example.phone", 1, at + 100, plain("Bob", "Incoming call").setOngoing(true));
        List<JSONObject> calls = items(call("get_notifications", new JSONObject().put("package_filter", "phone"), "client_a"));
        assertEquals(2, calls.size());
        assertTrue(calls.toString(), calls.get(0).getString("title").equals("Bob") && calls.get(0).getBoolean("active")
                && calls.get(1).getString("title").equals("Ann") && !calls.get(1).getBoolean("active"));
    }

    @Test
    public void theSameWordsAfterADismissalAreAnotherOne() throws Exception {
        StatusBarNotification first = post(SHOP, 1, T, plain("Missed call", "Ann").setWhen(T));
        post(SHOP, 1, T + 1000, plain("Missed call", "Ann").setWhen(T + 1000));
        List<JSONObject> all = items(list(30));
        assertEquals("only posted again: " + all, 1, all.size());
        assertEquals(T + 1000, all.get(0).getLong("posted_at"));

        dismiss(first);
        assertFalse(items(list(30)).get(0).getBoolean("active"));
        post(SHOP, 1, T + 2000, plain("Missed call", "Ann"));
        for (int call = 0; call < 3; call++) {
            all = items(list(30));
            assertEquals(all.toString(), 2, all.size());
            assertTrue(all.get(0).getBoolean("active") && all.get(0).has("notification_key"));
            assertFalse(all.get(1).toString(), all.get(1).getBoolean("active") || all.get(1).has("notification_key"));
            assertEquals(T + 2000, all.get(0).getLong("posted_at"));
        }
    }

    /** A mail app posts all of its notifications again when one comes or goes. */
    @Test
    public void anOldOnePostedAgainStaysBehindTheNewOne() throws Exception {
        post(SHOP, 1, T, plain("Ann", "Old mail").setWhen(T - 60_000));
        post(SHOP, 2, T + 5000, plain("Bob", "New mail").setWhen(T + 4000));
        post(SHOP, 1, T + 5001, plain("Ann", "Old mail").setWhen(T - 60_000));
        for (int call = 0; call < 3; call++) {
            List<JSONObject> all = items(list(30));
            assertEquals("[New mail, Old mail]", texts(list(30)).toString());
            assertEquals(T, all.get(1).getLong("posted_at"));
            assertTrue(all.toString(), all.get(0).getBoolean("active") && all.get(1).getBoolean("active")
                    && all.get(1).has("notification_key") && !all.get(1).has("when"));
        }
        post(SHOP, 1, T + 9000, plain("Ann", "Old mail").setWhen(T + 9000));
        assertEquals("another one with the same words", "[Old mail, New mail]", texts(list(30)).toString());
    }

    /** What it said in between is history, also when it says the first thing again and the listener has not heard of that. */
    @Test
    public void onlyWhatTheShadeShowsNowIsActive() throws Exception {
        post(SHOP, 1, T, plain("Door", "Open"));
        StatusBarNotification shut = post(SHOP, 1, T + 1, plain("Door", "Shut"));
        listener.cancelNotification(shut.getKey());
        up(SHOP, 1, T + 2, plain("Door", "Open"));
        for (int call = 0; call < 3; call++) {
            List<JSONObject> all = items(list(30));
            assertEquals("[Open, Shut, Open]", texts(list(30)).toString());
            assertTrue(all.get(0).getBoolean("active"));
            assertFalse(all.get(1).getBoolean("active") || all.get(2).getBoolean("active"));
        }
    }

    @Test
    public void aGroupIsListedWithItsSummary() throws Exception {
        for (int i = 1; i <= 3; i++) {
            post(CHAT, i, T + i, chat("Friend " + i + "|Hi " + i + "|" + (T + i)).setGroup("g"));
            post(CHAT, 99, T + i, plain("Chat", i + " new messages").setGroup("g").setGroupSummary(true));
        }
        // The app posts all of them again for the next message, the oldest chat last.
        post(CHAT, 3, T + 5001, chat("Friend 3|Hi 3|" + (T + 3), "Friend 3|And?|" + (T + 5000)).setGroup("g"));
        for (int i : new int[] {2, 1}) post(CHAT, i, T + 5010 - i, chat("Friend " + i + "|Hi " + i + "|" + (T + i)).setGroup("g"));
        for (int call = 0; call < 3; call++) {
            JSONObject answer = list(30);
            assertEquals("[And?, 3 new messages, Hi 3, 2 new messages, Hi 2, 1 new messages, Hi 1]", texts(answer).toString());
            assertTrue(items(answer).get(1).getBoolean("group_summary"));
            assertTrue("still to be answered", items(answer).get(4).getBoolean("replyable"));
        }
    }

    @Test
    public void protectedAppsAreNotCounted() throws Exception {
        for (int i = 0; i < 20; i++) post(BANK, i, T + i, plain("Sign-in", "Code " + i));
        for (int i = 0; i < 5; i++) post(SHOP, i, T + 100 + i, plain("Parcel", "No " + i));
        JSONObject answer = list(3);
        assertEquals(2, answer.getInt("more"));
        assertFalse(list(5).has("more"));
        assertFalse(answer.toString() + list(100), (answer.toString() + list(100)).contains("Code"));
        // The words for an app that is protected and one that is not there are the same.
        String[] hints = new String[2];
        for (int i = 0; i < 2; i++) {
            JSONObject none = call("get_notifications", new JSONObject().put("package_filter", i == 0 ? BANK : "com.example.none"), "client_a");
            assertEquals(0, none.getInt("count"));
            assertFalse(none.toString(), none.has("more"));
            hints[i] = none.getString("hint");
        }
        assertEquals(hints[0], hints[1]);
        assertTrue(hints[0], hints[0].contains("open it and look there"));
    }

    @Test
    public void nothingIsListedTwiceAfterTheListenerWasAway() throws Exception {
        for (int i = 0; i < 5; i++) post(SHOP, i, T + i, plain("Parcel", "No " + i));
        StatusBarNotification gone = post(SHOP, 9, T + 9, plain("Missed call", "Ann"));
        post(CHAT, 1, T + 10, chat("Lea|Coming?|" + (T + 10)));
        listener.onListenerDisconnected();
        listener.cancelNotification(gone.getKey());
        up(CHAT, 2, T + 20, chat("Ann|Lunch?|" + (T + 20)));
        listener.onListenerConnected();
        String all = "[Lunch?, Coming?, Ann, No 4, No 3, No 2, No 1, No 0]";
        assertEquals(all, texts(list(30)).toString());
        assertEquals(all, texts(list(30)).toString());
        post(SHOP, 9, T + 30, plain("Missed call", "Ann"));
        assertEquals("a second call", "[Ann, Lunch?, Coming?, Ann, No 4, No 3, No 2, No 1, No 0]", texts(list(30)).toString());

        // Android made a new listener: it knows what is up and nothing else.
        StatusBarNotification[] active = listener.getActiveNotifications();
        Collections.reverse(Arrays.asList(active));
        NotificationBridgeService next = Robolectric.buildService(NotificationBridgeService.class).get();
        for (StatusBarNotification sbn : active) shadowOf(next).addActiveNotification(sbn);
        listener = next;
        next.onListenerConnected();
        assertEquals("[Ann, Lunch?, Coming?, No 4, No 3, No 2, No 1, No 0]", texts(list(30)).toString());
        assertEquals("Lunch?", items(call("get_notifications", new JSONObject().put("only_replyable", true), "client_a")).get(0).getString("text"));
    }

    /** Posts a message while the list is being read. */
    public static class Busy extends NotificationBridgeService {
        Runnable meanwhile;

        @Override public StatusBarNotification[] getActiveNotifications() {
            StatusBarNotification[] active = super.getActiveNotifications();
            Runnable now = meanwhile;
            meanwhile = null;
            if (now != null) now.run();
            return active;
        }
    }

    @Test
    public void aMessageThatComesDuringTheReadingIsNotListedAsGone() throws Exception {
        Busy busy = Robolectric.buildService(Busy.class).get();
        NotificationBridgeService.instance = listener = busy;
        post(SHOP, 1, T, plain("Parcel", "Arrives"));
        busy.meanwhile = () -> post(CHAT, 1, T + 10, chat("Lea|Coming?|" + (T + 10)));
        JSONObject first = items(list(30)).get(0);
        assertEquals("Coming?", first.getString("text"));
        assertTrue(first.toString(), first.getBoolean("active") && first.getBoolean("replyable") && first.has("notification_key"));
    }

    @Test
    public void twoClientsReadWhileMessagesCome() throws Exception {
        for (int i = 0; i < 40; i++) post(SHOP, i, T + i, plain("Parcel " + i, "Arrives"));
        ExecutorService agents = Executors.newFixedThreadPool(2);
        AtomicBoolean end = new AtomicBoolean();
        try {
            List<Future<Integer>> polls = new ArrayList<>();
            for (String client : new String[] {"client_a", "client_b"}) {
                polls.add(agents.submit(() -> {
                    int n = 0, newest = -1;
                    for (; !end.get() || n < 20; n++) {
                        List<JSONObject> all = items(call("get_notifications", new JSONObject().put("limit", 100), client));
                        int last = -1;
                        long before = Long.MAX_VALUE;
                        for (JSONObject item : all) {
                            assertTrue("sorted", item.getLong("posted_at") <= before);
                            before = item.getLong("posted_at");
                            if (item.getString("package").equals(CHAT)) last = Math.max(last, Integer.parseInt(item.getString("text")));
                        }
                        assertTrue("message " + newest + " was there and is missing now: " + last, last >= newest);
                        newest = last;
                    }
                    return newest;
                }));
            }
            for (int i = 0; i < 60; i++) {
                post(CHAT, 1, T + 1000 + i, chat("Lea|" + i + "|" + (T + 1000 + i)));
                Thread.sleep(2);
            }
            end.set(true);
            for (Future<Integer> poll : polls) assertEquals(59, (int) poll.get());
        } finally {
            end.set(true);
            agents.shutdownNow();
        }
        assertEquals("40 parcels and 60 messages", 100, historySize());
    }

    // ---- A chat that is answered in its notification

    /** Answers the newest message with text; then happens once the app has it. */
    private JSONObject answer(String text, Runnable then) throws Exception {
        String key = items(call("get_notifications", new JSONObject().put("only_replyable", true), "client_a")).get(0).getString("reply_key");
        NotificationActions actions = ReflectionHelpers.getField(listener, "actions");
        Thread messenger = new Thread(() -> {
            try {
                for (int i = 0; i < 1000 && actions.acks.isEmpty(); i++) Thread.sleep(2);
                then.run();
            } catch (InterruptedException ignored) {
            }
        });
        messenger.start();
        JSONObject out = call("reply_notification", new JSONObject().put("reply_key", key).put("message", text), "client_a");
        messenger.join();
        assertEquals(out.toString(), "sent", out.optString("outcome"));
        assertEquals(out.toString(), "updated", out.optString("ack_signal"));
        return out;
    }

    private JSONObject answer(String text, Notification.Builder then) throws Exception {
        return answer(text, () -> post(CHAT, 1, T + 5000, then));
    }

    @Test
    public void anAnswerIsShownAndTheMessageStaysOne() throws Exception {
        String lea = "Lea|ok|" + (T + 1000);
        post(CHAT, 1, T + 1001, chat(lea));
        assertTrue(answer("On my way", chat(lea, "|On my way|" + (T + 5000))).getBoolean("reply_shown"));
        List<JSONObject> all = items(list(30));
        assertEquals("one message: " + all, 1, all.size());
        assertEquals("as old as before, so a script does not take it for the answer", T + 1001, all.get(0).getLong("posted_at"));
        assertTrue(all.get(0).getBoolean("active") && all.get(0).getBoolean("replyable") && all.get(0).has("notification_key"));

        // She says the same again.
        post(CHAT, 1, T + 9001, chat(lea, "|On my way|" + (T + 5000), "Lea|ok|" + (T + 9000)));
        all = items(list(30));
        assertEquals(all.toString(), 2, all.size());
        assertEquals(T + 9001, all.get(0).getLong("posted_at"));
        assertTrue(all.get(0).getBoolean("active") && !all.get(1).getBoolean("active"));
    }

    @Test
    public void onlyAnAnswerThatIsThereIsCalledShown() throws Exception {
        String lea = "Lea|Coming?|" + (T + 1000), old = "|Yes|" + (T + 500);
        post(CHAT, 1, T + 1001, chat(old, lea));
        assertFalse("the same words were sent before", answer("Yes", chat(old, lea).setSubText("2")).has("reply_shown"));
        assertFalse("Android's stand-in comes from nobody", answer("In 5 minutes", new Notification.Builder(app, "c").addAction(reply())
                .setStyle(new Notification.MessagingStyle(new Person.Builder().setName("").build()).addMessage("In 5 minutes", T + 6000,
                        new Person.Builder().setName("").build()))).has("reply_shown"));
        post(CHAT, 1, T + 1001, chat(old, lea));
        assertFalse("she wrote it", answer("Now", chat(old, lea, "Lea|Now|" + (T + 5000))).has("reply_shown"));

        // Apps without a chat style list the replies under the text.
        post(CHAT, 1, T + 8000, plain("Lea", "Coming?").addAction(reply()));
        assertTrue(answer("Sure", plain("Lea", "Coming?").addAction(reply()).setRemoteInputHistory(new CharSequence[] {"Sure"})).getBoolean("reply_shown"));
        assertFalse(answer("Sure thing", plain("Lea", "Coming?").addAction(reply()).setRemoteInputHistory(new CharSequence[] {"Sure"})).has("reply_shown"));
    }

    @Test
    public void nothingIsSaidAboutAnAppProtectedDuringTheAnswer() throws Exception {
        String lea = "Lea|Coming?|" + (T + 1000);
        post(CHAT, 1, T + 1001, chat(lea));
        JSONObject out = answer("See you", () -> {
            Prefs.saveSensitiveApps(app, Prefs.sensitiveApps(app).protect(CHAT));
            post(CHAT, 1, T + 5000, chat(lea, "|See you|" + (T + 5000)));
        });
        assertFalse(out.toString(), out.has("reply_shown") || out.has("title"));
    }

    /** Two of them say the same words, which are Android's. */
    @Test
    public void everyWithheldMessageIsListed() throws Exception {
        Resources system = Resources.getSystem();
        String notice = system.getString(system.getIdentifier("redacted_notification_message", "string", "android"));
        for (int i = 0; i < 2; i++) post(SHOP, 1, T + i, plain("Shop", notice));
        for (int call = 0; call < 3; call++) {
            List<JSONObject> all = items(list(30));
            assertEquals(all.toString(), 2, all.size());
            assertTrue(all.get(0).getBoolean("withheld") && all.get(1).getBoolean("withheld"));
            assertTrue(all.get(0).getBoolean("active") && !all.get(1).getBoolean("active"));
        }
    }
}
