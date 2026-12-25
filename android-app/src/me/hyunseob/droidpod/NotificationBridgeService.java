package me.hyunseob.droidpod;

import android.app.LocaleManager;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public class NotificationBridgeService extends NotificationListenerService {
    public static volatile NotificationBridgeService instance;

    /**
     * Whether the owner has granted notification access, whether or not
     * Android has connected this listener. The two differ after an update
     * or a restore: access stays granted while {@link #instance} is null,
     * the notification tools and webhooks do not work until Android reconnects
     * it, and the guard hides what it cannot tell, see {@link #known(Context)}.
     */
    static boolean isGranted(Context ctx) {
        NotificationManager nm =
                (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        return nm != null && nm.isNotificationListenerAccessGranted(
                new ComponentName(ctx, NotificationBridgeService.class));
    }

    private static final long DUPLICATE_WINDOW_MS = 60_000;
    private static final long ACK_WAIT_MS = 2000;
    private static final int MAX_OPERATIONS = 200;
    private static final int MAX_HISTORY = 200;
    /** Separates Android's key from what DroidPod adds, in a reply_key and a notification_key. */
    static final char KEY_SEP = '~';

    /** The conversation a replyable notification belongs to, as it was when read. */
    private static class ReplyTarget {
        final Notification.Action action;
        final RemoteInput[] remoteInputs;
        final String packageName;
        final String title;
        final String room;
        /** Hash of package + conversation; part of the reply_key handed to the client. */
        final String identity;

        ReplyTarget(Notification.Action action, RemoteInput[] remoteInputs, String packageName,
                String title, String room, String identity) {
            this.action = action;
            this.remoteInputs = remoteInputs;
            this.packageName = packageName;
            this.title = title;
            this.room = room;
            this.identity = identity;
        }
    }

    /**
     * What the notifications said, by posted_at, the newest last; see {@link #keep}. Fields of an entry that no
     * client gets: post (when Android last had it posted), message (the last one from somebody else), runs, and
     * gone (removed since).
     */
    private final List<JSONObject> history = Collections.synchronizedList(new ArrayList<>());
    /** Counts what the listener hears of, so that a reading can tell that something came meanwhile. */
    private volatile int posts;
    private final Map<String, ReplyTarget> replyTargets = new ConcurrentHashMap<>();
    final NotificationActions actions = new NotificationActions(this);

    // Static: these must outlive a listener rebind, and tsfunnel restarts never touch them.
    private static volatile OperationLog operations = new OperationLog(MAX_OPERATIONS);
    /** conversation identity + message -> uptime of the last send. Guarded by itself. */
    private static final Map<String, Long> recentReplies = new LinkedHashMap<>();

    /** notification key -> fingerprint of the content last pushed to the webhook. Guarded by itself. */
    private static final LinkedHashMap<String, String> pushed = new LinkedHashMap<String, String>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > MAX_OPERATIONS;
        }
    };

    /**
     * notification key -> what that notification says. Kept for every app and
     * whether or not Sensitive App Guard is on, so that switching it on, or
     * protecting one more app, hides what is already in the shade. Static: the
     * accessibility service reads what comes of it, and a listener rebind must
     * not empty it.
     */
    private static final Map<String, GuardRows.Shown> shownByKey = new ConcurrentHashMap<>();
    private static volatile Set<String> protectedTexts = Collections.emptySet();
    private static volatile GuardRows.Known known = GuardRows.Known.NOTHING;
    /** Whether Android tells this process of every notification: it connected the listener, and what was up then has been read. */
    private static volatile boolean listening;
    private static final long READ_AGAIN_MS = 2000, READ_AGAIN_MAX_MS = 60_000;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable readAgain = () -> { if (instance == this) readShown(); };
    private long readAgainMs;
    /** When {@link #isGranted} was last asked, and whether it was; null before. */
    private static volatile long[] granted;

    /**
     * What the notifications of protected apps say right now (normalized, see
     * {@link GuardText}). The system UI draws these in the shade, on the lock
     * screen and in heads-up banners, where the window's package is not theirs.
     * Empty without notification access: then nothing is known about them.
     */
    static Set<String> protectedTexts() {
        return protectedTexts;
    }

    /**
     * The same, with what it takes to tell whose notification a row of the shade shows. While the owner has granted
     * access and Android has not connected the listener, as in the first second of a process, that is not known.
     */
    static GuardRows.Known known(Context ctx) {
        if (listening) return known; // asked first: known is complete before this is set
        SensitiveApps apps = Prefs.sensitiveApps(ctx);
        if (apps.added().isEmpty() || !wasGranted(ctx)) return known;
        return GuardRows.Known.unsure(shownByKey.values(), apps::covers);
    }

    /** {@link #isGranted}, asked once a second at most: every look at the screen needs it. */
    private static boolean wasGranted(Context ctx) {
        long now = SystemClock.uptimeMillis();
        long[] last = granted;
        if (last == null || now - last[0] >= 1000) granted = last = new long[] {now, isGranted(ctx) ? 1 : 0};
        return last[1] != 0;
    }

    /** The list of protected apps is another one now; see {@link Prefs#saveSensitiveApps}. */
    static void protectedAppsChanged(Context ctx) {
        rebuildProtectedTexts(Prefs.sensitiveApps(ctx));
    }

    private static void rebuildProtectedTexts(SensitiveApps apps) {
        known = GuardRows.Known.of(shownByKey.values(), apps::covers);
        protectedTexts = known.hidden;
    }

    private void trackShown(StatusBarNotification sbn) {
        if (sbn == null) return;
        GuardRows.Shown now = shown(sbn);
        GuardRows.Shown was = shownByKey.put(sbn.getKey(), now);
        // Another app's counts as well: its rows are told from a protected app's by what they say.
        if (was == null || !was.same(now)) rebuildProtectedTexts(Prefs.sensitiveApps(this));
    }

    /** Every text field a notification can show in the shade. */
    private GuardRows.Shown shown(StatusBarNotification sbn) {
        GuardRows.Shown out = new GuardRows.Shown(sbn.getPackageName());
        try {
            out.clearable = sbn.isClearable();
            Notification n = sbn.getNotification();
            if (n == null) return out;
            GuardText.add(out.others, n.tickerText);
            Bundle x = n.extras;
            if (x == null) return out;
            for (String f : new String[] {Notification.EXTRA_TITLE, Notification.EXTRA_TITLE_BIG,
                    Notification.EXTRA_CONVERSATION_TITLE}) {
                GuardText.add(out.titles, x.getCharSequence(f));
            }
            for (String f : new String[] {Notification.EXTRA_TEXT, Notification.EXTRA_BIG_TEXT,
                    Notification.EXTRA_SUMMARY_TEXT}) {
                GuardText.add(out.bodies, x.getCharSequence(f));
            }
            GuardText.add(out.others, x.getCharSequence(Notification.EXTRA_SUB_TEXT));
            GuardText.add(out.others, x.getCharSequence(Notification.EXTRA_INFO_TEXT));
            CharSequence[] lines = x.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
            if (lines != null) {
                for (CharSequence line : lines) GuardText.add(out.bodies, line);
            }
            android.os.Parcelable[] messages = x.getParcelableArray(Notification.EXTRA_MESSAGES);
            if (messages != null) {
                for (android.os.Parcelable m : messages) {
                    if (!(m instanceof Bundle)) continue;
                    GuardText.add(out.bodies, ((Bundle) m).getCharSequence("text"));
                    GuardText.add(out.titles, ((Bundle) m).getCharSequence("sender"));
                }
            }
            judgeText(sbn.getPackageName(), x, out);
            // Always there while both run, and no secret: the status line and the alerts of another DroidPod.
            int id = sbn.getId();
            if (Edition.isOther(sbn.getPackageName()) && !out.standIn && !out.titles.isEmpty() && !out.bodies.isEmpty()
                    && (id == BridgeService.STATUS_NOTIFICATION_ID || id == BridgeService.ALERT_NOTIFICATION_ID)) {
                out.plain = true;
                out.withheld = false; // its title is the app's name anyway
            }
        } catch (Exception ignored) {
            // A notification that cannot be read hides nothing; the rest still does.
        }
        return out;
    }

    /**
     * Whether Android put a notice in place of the text: since version 15 it
     * keeps one-time codes from apps such as this one, while the shade goes on
     * showing them.
     */
    private void judgeText(String pkg, Bundle extras, GuardRows.Shown out) {
        CharSequence text = extras.getCharSequence(Notification.EXTRA_TEXT);
        if (Build.VERSION.SDK_INT < 35 || text == null) return;
        Resources system = Resources.getSystem();
        int id = system.getIdentifier("redacted_notification_message", "string", "android");
        if (id != 0) {
            // It is in the phone's language, and DroidPod may be set to another one.
            Configuration phone = new Configuration();
            phone.setLocales(getSystemService(LocaleManager.class).getSystemLocales());
            out.standIn = system.getString(id).contentEquals(text)
                    || createConfigurationContext(phone).getString(id).contentEquals(text);
            out.withheld = out.standIn;
            return;
        }
        try {
            // Without that text there is only its title to go by, which is the app's name then. That may
            // hide a row too many, but it is no reason to tell a client that the text is missing.
            PackageManager pm = getPackageManager();
            out.withheld = GuardText.normalize(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)))
                    .equals(GuardText.normalize(extras.getCharSequence(Notification.EXTRA_TITLE)));
        } catch (PackageManager.NameNotFoundException ignored) {
        }
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        instance = this;
        readAgainMs = READ_AGAIN_MS;
        readShown();
    }

    /** Takes over what is up. While Android does not hand it over, it is asked again after 2 s, 4 s and so on up to every minute. */
    private void readShown() {
        main.removeCallbacks(readAgain);
        main.postDelayed(readAgain, readAgainMs); // taken back once it has been read
        readAgainMs = Math.min(2 * readAgainMs, READ_AGAIN_MAX_MS);
        try {
            StatusBarNotification[] active = getActiveNotifications();
            // Unknown is not empty: what was hidden before stays hidden.
            if (active == null) return;
            Map<String, GuardRows.Shown> now = new LinkedHashMap<>();
            for (StatusBarNotification sbn : active) {
                if (sbn != null) now.put(sbn.getKey(), shown(sbn));
            }
            // All of them first, then one rebuild: a screen read in between must
            // not find the texts of half of the notifications.
            shownByKey.keySet().retainAll(now.keySet());
            shownByKey.putAll(now);
            rebuildProtectedTexts(Prefs.sensitiveApps(this));
            listening = true;
            main.removeCallbacks(readAgain);
            synchronized (history) {
                for (JSONObject old : history) if (!now.containsKey(old.optString("key"))) old.put("gone", true);
            }
            for (StatusBarNotification sbn : active) {
                if (sbn != null) recordNotification(sbn);
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onListenerDisconnected() {
        super.onListenerDisconnected();
        main.removeCallbacks(readAgain);
        if (instance != this) return; // Android has connected another one by now
        instance = null;
        listening = false;
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn != null) {
            PhoneAccessibilityService.uncoverFor(sbn.getNotification());
            posts++;
            trackShown(sbn);
            JSONObject recorded = recordNotification(sbn);
            signalAck(sbn.getKey(), "updated");
            // Only a notification that arrives now is pushed. The ones replayed
            // when the listener connects were, or were not, pushed in their time.
            if (recorded != null) pushWebhook(sbn, recorded);
        }
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        if (sbn != null) {
            if (shownByKey.remove(sbn.getKey()) != null) rebuildProtectedTexts(Prefs.sensitiveApps(this));
            // A dismissed notification's PendingIntent must not stay replyable forever.
            replyTargets.remove(sbn.getKey());
            markGone(sbn.getKey());
            synchronized (pushed) {
                pushed.remove(sbn.getKey());
            }
            signalAck(sbn.getKey(), "removed");
        }
    }

    /**
     * Hands a freshly posted notification to the webhook. Apps re-post a
     * notification for many reasons that are not news (a progress bar moving,
     * a silent refresh, a group being re-sorted), so one whose content was
     * already pushed is skipped, and progress notifications are left out, as
     * are those without title and text.
     */
    private void pushWebhook(StatusBarNotification sbn, JSONObject recorded) {
        try {
            Notification notif = sbn.getNotification();
            Bundle extras = notif.extras;
            if (hasProgress(extras) || isBlank(extras)) return;
            String key = sbn.getKey();
            String title = recorded.optString("title", "");
            String text = recorded.optString("text", "");
            String print = contentPrint(title, text, extras);
            synchronized (pushed) {
                if (print.equals(pushed.get(key))) return;
            }

            JSONObject n = new JSONObject();
            n.put("id", key);
            n.put("package", sbn.getPackageName());
            n.put("title", title);
            if (recorded.has("room")) n.put("room", recorded.optString("room"));
            n.put("text", text);
            n.put("timestamp", sbn.getPostTime() / 1000);
            n.put("replyable", recorded.has("reply_key"));
            if (recorded.has("reply_key")) n.put("reply_key", recorded.optString("reply_key"));
            // Pause, Sensitive App Guard and the package filter are applied in
            // there. What they hold back is not remembered as pushed.
            if (Webhooks.dispatchNotificationWebhook(this, n)) {
                synchronized (pushed) {
                    pushed.put(key, print);
                }
            }
        } catch (Exception ignored) {
        }
    }

    static boolean hasProgress(Bundle extras) {
        return extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0) > 0
                || extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false);
    }

    /** What a notification says, as a hash. The time of the newest message tells a second "ok" from a re-post of the first. */
    static String contentPrint(String title, String text, Bundle extras) {
        return sha8(title + "\n" + text + "\n" + lastMessageTime(extras));
    }

    /** The timestamp of the newest MessagingStyle message, or 0 for any other notification. */
    private static long lastMessageTime(Bundle extras) {
        try {
            android.os.Parcelable[] messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES);
            if (messages == null || messages.length == 0) return 0;
            android.os.Parcelable last = messages[messages.length - 1];
            return last instanceof Bundle ? ((Bundle) last).getLong("time", 0) : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    /**
     * The last message from somebody else, with its sender and time, or "" when that cannot be told. An app posts
     * a conversation again for the owner's reply or for a message in another chat, and this stays the same then.
     */
    private static String incoming(Bundle extras) {
        android.os.Parcelable[] messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES);
        for (int i = messages == null ? -1 : messages.length - 1; i >= 0; i--) {
            if (!(messages[i] instanceof Bundle)) return "";
            Bundle m = (Bundle) messages[i];
            CharSequence sender = m.getCharSequence("sender");
            if (sender == null) continue;
            long time = m.getLong("time", 0);
            // One from nobody is Android's stand-in, see endsInStandIn.
            return sender.length() == 0 || time <= 0 ? "" : time + "\n" + sender + "\n" + m.getCharSequence("text");
        }
        return "";
    }

    /**
     * Whether a notification shows text as what the owner sent last, and did not when it was read before: as a
     * message without a sender, or first in the replies an app lists under its text.
     */
    static boolean showsReply(Bundle before, Bundle now, String text) {
        Bundle was = lastSent(before), is = lastSent(now);
        String sent = text.trim();
        if (is != null && sent.equals(charSeq(is.getCharSequence("text")))
                && (was == null || !sent.equals(charSeq(was.getCharSequence("text"))) || was.getLong("time") != is.getLong("time"))) {
            return true;
        }
        CharSequence[] replies = now.getCharSequenceArray(Notification.EXTRA_REMOTE_INPUT_HISTORY);
        return replies != null && replies.length > 0 && sent.equals(charSeq(replies[0]))
                && !Arrays.toString(replies).equals(Arrays.toString(before.getCharSequenceArray(Notification.EXTRA_REMOTE_INPUT_HISTORY)));
    }

    private static Bundle lastSent(Bundle extras) {
        android.os.Parcelable[] messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES);
        for (int i = messages == null ? -1 : messages.length - 1; i >= 0; i--) {
            // An empty sender is not the owner, see endsInStandIn.
            if (messages[i] instanceof Bundle && ((Bundle) messages[i]).getCharSequence("sender") == null) return (Bundle) messages[i];
        }
        return null;
    }

    /**
     * Whether the newest message is the one Android puts in place of a message it withholds. It comes from
     * nobody, and its time is that of the reading, so it is another one each time.
     */
    static boolean endsInStandIn(Bundle extras) {
        android.os.Parcelable[] messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES);
        if (messages == null || messages.length == 0 || !(messages[messages.length - 1] instanceof Bundle)) return false;
        CharSequence sender = ((Bundle) messages[messages.length - 1]).getCharSequence("sender");
        return sender != null && sender.length() == 0;
    }

    private void signalAck(String key, String signal) {
        actions.signal(key, signal);
    }

    static String charSeq(CharSequence cs) {
        return cs == null ? "" : cs.toString().trim();
    }

    /** The text phone_notifications reports: the long one where there is one. */
    static String textOf(Bundle extras) {
        String bigText = charSeq(extras.getCharSequence(Notification.EXTRA_BIG_TEXT));
        return !bigText.isEmpty() ? bigText : charSeq(extras.getCharSequence(Notification.EXTRA_TEXT));
    }

    static String sha8(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(8);
            for (int i = 0; i < 4; i++) sb.append(String.format("%02x", d[i]));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(s.hashCode());
        }
    }

    private static String roomOf(Bundle extras) {
        String room = charSeq(extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE));
        return !room.isEmpty() ? room : charSeq(extras.getCharSequence(Notification.EXTRA_SUB_TEXT));
    }

    /**
     * Whose notification this is, as a hash: the app and its own conversation id
     * (shortcutId) when it has one, since a title can be the sender's name and
     * change with every message.
     */
    static String identityOf(StatusBarNotification sbn) {
        Notification notif = sbn.getNotification();
        String room = roomOf(notif.extras);
        String shortcut = Build.VERSION.SDK_INT >= 26 && notif.getShortcutId() != null
                ? notif.getShortcutId() : "";
        String conversation = !shortcut.isEmpty() ? "s:" + shortcut
                : !room.isEmpty() ? "r:" + room
                : "t:" + charSeq(notif.extras.getCharSequence(Notification.EXTRA_TITLE));
        return sha8(sbn.getPackageName() + "\n" + conversation);
    }

    /** Reads the reply target a notification currently offers. */
    private static ReplyTarget targetOf(StatusBarNotification sbn) {
        Notification notif = sbn.getNotification();
        if (notif == null || notif.actions == null || notif.extras == null) return null;
        for (Notification.Action act : notif.actions) {
            RemoteInput[] inputs = act.getRemoteInputs();
            if (inputs == null || inputs.length == 0 || act.actionIntent == null) continue;
            Bundle extras = notif.extras;
            // One that names nobody may be from somebody else the next time it is posted.
            boolean nameless = isBlank(extras) && roomOf(extras).isEmpty()
                    && (Build.VERSION.SDK_INT < 26 || notif.getShortcutId() == null);
            return new ReplyTarget(act, inputs, sbn.getPackageName(),
                    charSeq(extras.getCharSequence(Notification.EXTRA_TITLE)), roomOf(extras),
                    nameless ? sha8(identityOf(sbn) + sbn.getPostTime()) : identityOf(sbn));
        }
        return null;
    }

    private static String replyKey(String sbnKey, ReplyTarget t) {
        return sbnKey + KEY_SEP + t.identity;
    }

    /** Whether a notification has neither title nor text, like the empty head of a group or a running stopwatch. */
    static boolean isBlank(Bundle extras) {
        return textOf(extras).isEmpty() && charSeq(extras.getCharSequence(Notification.EXTRA_TITLE)).isEmpty();
    }

    /** Whether a blank one is of use all the same: it has buttons, or something to see in the shade. */
    private static boolean isUsable(Notification n) {
        return (n.flags & Notification.FLAG_GROUP_SUMMARY) == 0
                && (drawsItself(n) || (n.actions != null && n.actions.length > 0));
    }

    /** Whether the app draws the notification with a layout of its own; no field tells what that says. */
    private static boolean drawsItself(Notification n) {
        return n.contentView != null || n.bigContentView != null || n.extras.getBoolean("android.contains.customView");
    }

    /**
     * Whether Android withheld text, the short one of sbn. Every reading of the list asks this for all that is
     * up, and Android takes a millisecond to tell, so it is asked again only when the text is another one now.
     */
    private boolean withheld(StatusBarNotification sbn, String text) {
        GuardRows.Shown posted = shownByKey.get(sbn.getKey());
        return (posted != null && posted.bodies.contains(GuardText.normalize(text)) ? posted : shown(sbn)).standIn;
    }

    /** Adds sbn to the history and returns what was stored, or null when it is not kept. */
    private JSONObject recordNotification(StatusBarNotification sbn) {
        String pkg = sbn.getPackageName();
        if (BridgeService.PACKAGE.equals(pkg)) return null;

        Notification notif = sbn.getNotification();
        if (notif == null) return null;
        Bundle extras = notif.extras;
        if (extras == null) return null;

        String title = charSeq(extras.getCharSequence(Notification.EXTRA_TITLE));
        String text = textOf(extras);
        String room = roomOf(extras);
        boolean blank = isBlank(extras);
        if (blank && !isUsable(notif)) return null;

        String key = sbn.getKey();
        ReplyTarget target = targetOf(sbn);
        if (target != null) replyTargets.put(key, target);
        else replyTargets.remove(key);

        try {
            JSONObject obj = new JSONObject();
            obj.put("key", key);
            obj.put("package", pkg);
            obj.put("posted_at", sbn.getPostTime());
            if (blank && drawsItself(notif)) obj.put("custom_view", true);
            if (!title.isEmpty()) obj.put("title", title);
            if (!room.isEmpty()) obj.put("room", room);
            obj.put("text", text);
            // Android 15 can leave the long text of one it withholds as it is; then the list has the text.
            if (!blank && text.equals(charSeq(extras.getCharSequence(Notification.EXTRA_TEXT))) && withheld(sbn, text)) {
                obj.put("withheld", true);
            }
            if (target != null) obj.put("reply_key", replyKey(key, target));
            obj.put("notification_key", NotificationActions.key(sbn));
            obj.put("post", sbn.getPostTime());
            if (notif.when > 0) obj.put("when", notif.when);
            String message = incoming(extras);
            if (!message.isEmpty()) obj.put("message", message);
            else if (NotificationActions.runs(sbn)) obj.put("runs", true);
            keep(obj, blank);
            return obj;
        } catch (Exception ignored) {
            return null;
        }
    }

    /**
     * Puts an entry into the history. When it is no news, it takes the place of the one it repeats, so that neither
     * reading the list nor an app that posts again and again pushes out, or down, what somebody wrote.
     */
    private void keep(JSONObject now, boolean blank) throws Exception {
        String key = now.optString("key");
        long post = now.optLong("post");
        synchronized (history) {
            boolean latest = true;
            for (int i = history.size() - 1; i >= 0; i--) {
                JSONObject old = history.get(i);
                if (!key.equals(old.optString("key"))) continue;
                boolean same = now.optString("notification_key").equals(old.optString("notification_key"));
                boolean sameMessage = now.has("message") && now.optString("message").equals(old.optString("message"));
                // The same words after it was gone are another one: a second missed call.
                // So is another withheld one: the words are Android's.
                boolean goesOn = latest && !old.has("gone") && !now.has("withheld")
                        && (same || (now.has("runs") && old.has("runs")));
                latest = false;
                // A stopwatch is posted again and again, and there is nothing in it to look back at.
                boolean mute = blank && !old.has("title") && old.optString("text").isEmpty();
                if (!sameMessage && !goesOn && !mute && !(same && post == old.optLong("post"))) continue;
                // A mail app that sorts its notifications again posts the old ones with the time of the mail.
                boolean sameEvent = goesOn && same && now.has("when") && now.optLong("when") == old.optLong("when");
                if (sameMessage || sameEvent || (goesOn && now.has("runs") && old.has("runs"))) {
                    // It is as old as the message, or as what runs: a download that ticks does not stand before a new message.
                    history.set(i, now.put("posted_at", old.optLong("posted_at")));
                    return;
                }
                history.remove(i);
                break;
            }
            while (history.size() >= MAX_HISTORY && dropOldest()) { }
            int at = history.size();
            while (at > 0 && history.get(at - 1).optLong("posted_at") > now.optLong("posted_at")) at--;
            history.add(at, now);
        }
    }

    /** Drops the oldest entry, but never what is still up; false when all of it is. */
    private boolean dropOldest() {
        int oldest = -1;
        Set<String> later = new HashSet<>();
        for (int i = history.size() - 1; i >= 0; i--) {
            String key = history.get(i).optString("key");
            if (!later.add(key) || !shownByKey.containsKey(key)) oldest = i;
        }
        if (oldest >= 0) history.remove(oldest);
        return oldest >= 0;
    }

    private void markGone(String key) {
        synchronized (history) {
            try {
                for (JSONObject old : history) if (key.equals(old.optString("key"))) old.put("gone", true);
            } catch (JSONException ignored) {
            }
        }
    }

    /**
     * Reads what is up now, with the notification_key of each, and records what the listener has not heard of yet.
     * What the history has already is left alone: every reading of the list comes through here.
     */
    private void readActive(Map<String, StatusBarNotification> live, Map<String, String> keys) {
        live.clear();
        keys.clear();
        try {
            StatusBarNotification[] active = getActiveNotifications();
            if (active == null) return;
            Set<String> recorded = new HashSet<>();
            synchronized (history) {
                for (JSONObject old : history) recorded.add(old.optString("notification_key") + " " + old.optLong("post"));
            }
            for (StatusBarNotification sbn : active) {
                String key = sbn.getKey();
                live.put(key, sbn);
                Notification n = sbn.getNotification();
                if (n == null || n.extras == null || BridgeService.PACKAGE.equals(sbn.getPackageName())) continue;
                String shown = NotificationActions.key(sbn);
                keys.put(key, shown);
                if (!recorded.contains(shown + " " + sbn.getPostTime())) {
                    recordNotification(sbn);
                } else if (!replyTargets.containsKey(key)) {
                    ReplyTarget target = targetOf(sbn);
                    if (target != null) replyTargets.put(key, target);
                }
            }
        } catch (Exception ignored) {
        }
    }

    public JSONObject getNotifications(String pkgFilter, int limit, boolean onlyReplyable) throws Exception {
        Map<String, StatusBarNotification> live = new HashMap<>();
        Map<String, String> liveKeys = new HashMap<>();
        // One that comes during the reading would be listed as if it were gone already.
        int before;
        int reads = 0;
        do {
            before = posts;
            readActive(live, liveKeys);
        } while (before != posts && ++reads < 3);
        // Targets whose notification is gone can no longer be replied to.
        replyTargets.keySet().retainAll(live.keySet());

        int max = Math.max(1, Math.min(limit, 100));
        // Checked on every read, so the switch in the app takes effect at once
        // for notifications that were recorded before it was flipped.
        boolean guard = Prefs.sensitiveGuardEnabled(this);
        SensitiveApps apps = Prefs.sensitiveApps(this);
        JSONArray arr = new JSONArray();
        int more = 0;
        Set<String> seen = new HashSet<>();
        Set<String> shownKeys = new HashSet<>();

        synchronized (history) {
            for (int i = history.size() - 1; i >= 0; i--) {
                JSONObject item = history.get(i);
                String pkg = item.optString("package", "");
                String key = item.optString("key");
                // The others of its key are what it said before.
                String shownKey = item.optString("notification_key");
                boolean shown = shownKey.equals(liveKeys.get(key)) && shownKeys.add(key);
                if (guard && apps.covers(pkg)) continue;
                if (pkgFilter != null && !pkgFilter.isEmpty() && !pkg.contains(pkgFilter)) continue;
                // Only a key that still names the same conversation is offered for replying.
                String replyKey = item.optString("reply_key", "");
                ReplyTarget target = replyTargets.get(key);
                boolean replyable = shown && target != null && replyKey.equals(replyKey(key, target));
                if (onlyReplyable && !replyable) continue;
                if (!seen.add(key + "|" + item.optLong("posted_at") + "|" + item.optString("text"))) continue;
                if (arr.length() >= max) {
                    more++;
                    continue;
                }

                JSONObject out = new JSONObject();
                out.put("package", pkg);
                out.put("posted_at", item.optLong("posted_at"));
                if (item.has("custom_view")) out.put("custom_view", true);
                if (item.has("title")) out.put("title", item.optString("title"));
                if (item.has("room")) out.put("room", item.optString("room"));
                out.put("text", item.optString("text"));
                if (item.has("withheld")) out.put("withheld", true);
                out.put("active", shown);
                out.put("replyable", replyable);
                if (replyable) out.put("reply_key", replyKey);
                if (shown) NotificationActions.describe(live.get(key), shownKey, out);
                arr.put(out);
            }
        }

        JSONObject out = new JSONObject();
        out.put("count", arr.length());
        if (more > 0) out.put("more", more);
        // The same words whether the app is missing, silent or protected.
        if (arr.length() == 0 && pkgFilter != null && !pkgFilter.isEmpty()) {
            out.put("hint", "No notification matches. package_filter is part of the package name (phone_list_apps gives it), "
                    + "not the app's name. If the app posts none, open it and look there.");
        }
        out.put("notifications", arr);
        return out;
    }

    /**
     * Sends a RemoteInput reply. With an operation_id the call is idempotent:
     * a repeat returns the first call's result instead of sending again. The
     * id belongs to the client that chose it and to this one message.
     *
     * @param client the paired client that is calling, as tsfunnel names it
     */
    private static final Set<String> REPLY_KEYS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "reply_key", "message", "operation_id", "allow_duplicate")));

    public JSONObject reply(JSONObject p, String client) throws Exception {
        PhoneAccessibilityService.validateOptions(p, REPLY_KEYS, true, "phone_reply_notification", null);
        String print = sha8(p.optString("reply_key", "")) + sha8(p.optString("message", ""));
        return once(this, p, client, print, () -> doReply(p));
    }

    /** One delivery to an app, whose result a repeated operation_id gets instead of a second one. */
    interface Delivery {
        JSONObject run() throws Exception;
    }

    /** As a new process has it: only what was saved is known. */
    static void restartOperationsForTest() {
        operations = new OperationLog(MAX_OPERATIONS);
    }

    /** @param print what the request is for, so that the same id for another request is refused */
    static JSONObject once(NotificationBridgeService ns, JSONObject p, String client, String print, Delivery work)
            throws Exception {
        String opId = p.optString("operation_id", "").trim();
        if (opId.isEmpty()) return work.run();

        OperationLog log = operations;
        log.open(new OperationStore(ns));
        OperationLog.Claim claim = log.begin(client, opId, print);
        switch (claim.state) {
            case OperationLog.IN_FLIGHT:
                throw BridgeException.unknown("in_flight",
                        "The first call with this operation_id is still running; nothing was sent again.");
            case OperationLog.DONE:
                JSONObject first;
                try {
                    first = new JSONObject(claim.result);
                } catch (JSONException e) {
                    throw resultLost();
                }
                // It did go out, so that is still the answer. Who it went
                // to is not, once the owner has protected the app.
                if (ns.isProtected(first.optString("package"))) {
                    first.remove("title");
                    first.remove("room");
                }
                return first.put("duplicate_operation", true);
            case OperationLog.LOST:
                throw resultLost();
            case OperationLog.CONFLICT:
                throw BridgeException.notSent("operation_id_conflict",
                        "This operation_id was already used for a different request; nothing was sent.");
            default:
                break;
        }
        JSONObject result = null;
        boolean lost = false;
        try {
            result = work.run();
            return result;
        } catch (BridgeException e) {
            if (BridgeException.UNKNOWN.equals(e.outcome)) result = e.toJson(true);
            throw e;
        } catch (Throwable t) {
            // An app that hangs, or a fault: a repeat gets what RpcDispatcher makes of it, sent, unknown or not_sent.
            result = Ask.wholeResult();
            lost = result == null && Ask.inputWent();
            throw t;
        } finally {
            if (lost) {
                log.lose(client, opId, print);
            } else {
                // A not_sent attempt delivered nothing, so the same id may try again.
                // The screen it led to is for this answer only; a repeat comes later.
                JSONObject kept = result == null ? null : new JSONObject(result.toString());
                if (kept != null) kept.remove("screen");
                log.finish(client, opId, print, kept == null ? null : kept.toString(),
                        kept == null ? null : OperationStore.brief(kept));
            }
        }
    }

    private static BridgeException resultLost() {
        return BridgeException.unknown("bridge_interrupted", "The first call with this operation_id was cut off, as by a "
                + "restart of DroidPod; it may have gone out. Nothing was sent again.")
                .put("hint", "Check the conversation or the app. Only if it did not arrive, "
                        + "call again with a new operation_id.");
    }

    boolean isProtected(String pkg) {
        return Prefs.sensitiveGuardEnabled(this) && Prefs.sensitiveApps(this).covers(pkg);
    }

    /** Whether the app has posted the notification again with the reply in it. */
    private boolean replyShown(StatusBarNotification before, String text) {
        try {
            StatusBarNotification[] now = getActiveNotifications(new String[] {before.getKey()});
            return now != null && now.length > 0
                    && showsReply(before.getNotification().extras, now[0].getNotification().extras, text);
        } catch (Exception e) {
            // It was sent; what cannot be read does not change that.
            return false;
        }
    }

    private JSONObject doReply(JSONObject p) throws Exception {
        String replyKey = p.optString("reply_key", "");
        String message = p.optString("message", "");
        if (replyKey.isEmpty()) throw BridgeException.notSent("invalid_args", "reply_key is required.");
        if (message.isEmpty()) throw BridgeException.notSent("invalid_args", "message is required.");

        int sep = replyKey.lastIndexOf(KEY_SEP);
        if (sep <= 0) {
            throw BridgeException.notSent("notification_gone", "This reply_key is not valid.");
        }
        String sbnKey = replyKey.substring(0, sep);
        String identity = replyKey.substring(sep + 1);

        // Re-read the live notification right before sending: the key may now
        // belong to another conversation, or to nothing at all.
        StatusBarNotification[] active = getActiveNotifications(new String[] {sbnKey});
        StatusBarNotification sbn = active != null && active.length > 0 ? active[0] : null;
        if (sbn == null) {
            replyTargets.remove(sbnKey);
            throw BridgeException.notSent("notification_gone", "That notification is no longer active.");
        }
        if (isProtected(sbn.getPackageName())) {
            throw BridgeException.blockedApp(sbn.getPackageName());
        }
        ReplyTarget target = targetOf(sbn);
        if (target == null) {
            replyTargets.remove(sbnKey);
            throw BridgeException.notSent("not_replyable", "That notification no longer offers a reply action.");
        }
        replyTargets.put(sbnKey, target);
        if (!target.identity.equals(identity)) {
            throw BridgeException.notSent("notification_changed",
                            "That notification now belongs to a different conversation.")
                    .put("current_title", target.title)
                    .put("current_room", target.room);
        }

        String dupKey = target.identity + "\n" + message;
        long nowMs = SystemClock.elapsedRealtime();
        Long before;
        synchronized (recentReplies) {
            for (Iterator<Long> it = recentReplies.values().iterator(); it.hasNext(); ) {
                if (nowMs - it.next() > DUPLICATE_WINDOW_MS) it.remove();
            }
            before = recentReplies.get(dupKey);
            if (before != null && !p.optBoolean("allow_duplicate", false)) {
                throw BridgeException.notSent("duplicate_suspected",
                                "The same message went to this conversation " + (nowMs - before) / 1000 + "s ago.")
                        .put("seconds_ago", (nowMs - before) / 1000);
            }
            // Before it goes out: another agent may be sending the same one right now.
            recentReplies.put(dupKey, nowMs);
        }

        Intent fillIn = new Intent();
        Bundle results = new Bundle();
        for (RemoteInput ri : target.remoteInputs) {
            results.putCharSequence(ri.getResultKey(), message);
        }
        RemoteInput.addResultsToIntent(target.remoteInputs, fillIn, results);
        if (Build.VERSION.SDK_INT >= 28) {
            RemoteInput.setResultsSource(fillIn, RemoteInput.SOURCE_FREE_FORM_INPUT);
        }

        NotificationActions.Ack ack = new NotificationActions.Ack(sbnKey, false);
        actions.acks.add(ack);
        boolean sent = false;
        try {
            try {
                InputPauseGuard.beforeInput(this);
                target.action.actionIntent.send(this, 0, fillIn);
            } catch (PendingIntent.CanceledException e) {
                replyTargets.remove(sbnKey);
                throw BridgeException.notSent("notification_gone", "The app cancelled that reply action.");
            }
            sent = true;
            // Delivery to the app is done; an updated or dismissed notification
            // is the app saying it handled the reply.
            boolean acked = ack.latch.await(ACK_WAIT_MS, TimeUnit.MILLISECONDS);

            JSONObject out = new JSONObject();
            out.put("outcome", BridgeException.SENT);
            out.put("package", target.packageName);
            // Asked again: the owner may have protected the app during the wait.
            boolean named = !isProtected(target.packageName);
            if (named && !target.title.isEmpty()) out.put("title", target.title);
            if (named && !target.room.isEmpty()) out.put("room", target.room);
            out.put("app_acknowledged", acked);
            if (acked) out.put("ack_signal", ack.signal);
            if (named && "updated".equals(ack.signal) && replyShown(sbn, message)) out.put("reply_shown", true);
            return out;
        } finally {
            actions.acks.remove(ack);
            if (!sent) {
                synchronized (recentReplies) {
                    if (before == null) recentReplies.remove(dupKey);
                    else recentReplies.put(dupKey, before);
                }
            }
        }
    }
}
