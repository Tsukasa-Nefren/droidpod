package me.hyunseob.droidpod;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.WindowManager;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONObject;

/** Android 10+ lets an ordinary app read the clipboard only with window focus.
 * A read briefly opens a separate task. Writes never take focus. */
public final class ClipboardActivity extends Activity {
    /** How long a read waits for the focus: a phone under load takes two seconds and more to open a window. */
    private static final int MAX_MS = 5000;
    /** How long it then waits for the window to go, so that the next call does not find it on the screen. */
    private static final int CLOSE_MS = 500;
    /** How long Android may then still list it. */
    private static final int LISTED_MS = 1500;
    /** How often it looks again whether the app beside it has said its name. */
    private static final int LOOK_MS = 100;
    private static final String REQUEST_ID = "clipboard_request";
    private static final String SENSITIVE = "android.content.extra.IS_SENSITIVE";
    private static final AtomicReference<Request> pending = new AtomicReference<>();

    private static final class Request {
        final String id = UUID.randomUUID().toString();
        final CountDownLatch done = new CountDownLatch(1);
        final CountDownLatch closed = new CountDownLatch(1);
        final long deadline;
        volatile boolean cancelled;
        volatile boolean opened;
        /** An app beside it has not said its name so far, so nothing was read. */
        volatile boolean slow;
        JSONObject result;
        BridgeException error;

        Request(long deadline) { this.deadline = deadline; }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable close = this::finishAndRemoveTask, look = this::readInFront;
    private Request request;
    private boolean handled;

    static JSONObject write(Context ctx, String text) throws Exception {
        ClipData clip = ClipData.newPlainText("DroidPod", text);
        try {
            ctx.getSystemService(ClipboardManager.class).setPrimaryClip(clip);
        } catch (RuntimeException e) {
            throw BridgeException.unknown("clipboard_unavailable", "Could not confirm clipboard write.");
        }
        return new JSONObject().put("outcome", "sent").put("action", "write");
    }

    static JSONObject read(Context ctx, long deadline) throws Exception {
        if (Build.VERSION.SDK_INT < 29) return readFocused(ctx);
        Request r = new Request(Math.min(deadline, SystemClock.uptimeMillis() + MAX_MS));
        pending.set(r);
        try {
            ctx.startActivity(new Intent(ctx, ClipboardActivity.class)
                    .putExtra(REQUEST_ID, r.id)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK
                            | Intent.FLAG_ACTIVITY_NO_ANIMATION | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS));
            boolean done = r.done.await(r.deadline - SystemClock.uptimeMillis(), TimeUnit.MILLISECONDS);
            if (!done) r.cancelled = true;
            // Let the previous app regain focus, but keep a completed read even if destruction lags.
            if (r.opened) r.closed.await(Math.min(CLOSE_MS, deadline - SystemClock.uptimeMillis()), TimeUnit.MILLISECONDS);
            // Android lists the window a little longer, and the next call would be refused for it.
            PhoneAccessibilityService ax = PhoneAccessibilityService.instance;
            if (r.opened && ax != null) ax.awaitOwnWindowGone(Math.min(LISTED_MS, deadline - SystemClock.uptimeMillis()));
            if (done && r.error != null) throw r.error;
            if (done && r.result != null) return r.result;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException e) {
            throw unavailable("Could not read clipboard text.");
        } finally {
            r.cancelled = true;
            pending.compareAndSet(r, null);
        }
        if (r.slow) throw new Ask.AppSlow(-1);
        throw unavailable("The clipboard was not read: DroidPod did not get the focus, without which Android refuses it.");
    }

    private static BridgeException unavailable(String why) {
        return BridgeException.notSent("clipboard_unavailable", why);
    }

    private static BridgeException empty() {
        return BridgeException.notSent("clipboard_empty", "The clipboard is empty or holds no text.");
    }

    static JSONObject readFocused(Context ctx) throws Exception {
        ClipData clip = ctx.getSystemService(ClipboardManager.class).getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) throw empty();
        // Never coerce a URI or intent into text or open a content provider.
        CharSequence raw = clip.getItemAt(0).getText();
        if (raw == null) throw empty();
        PersistableBundle extras = clip.getDescription().getExtras();
        String text = raw.toString();
        Prefs.getPairingCode(ctx);
        Prefs.webhookUrl(ctx);
        String authKey = ctx.getSharedPreferences(Prefs.PREFS, MODE_PRIVATE).getString(Prefs.KEY_AUTHKEY, "");
        if (text.contains("tskey-") || (!authKey.isEmpty() && text.contains(authKey))
                || (extras != null && extras.getBoolean(SENSITIVE))
                || !text.equals(Prefs.redactOwnSecrets(text))
                || (Prefs.sensitiveGuardEnabled(ctx) && GuardText.matches(text, NotificationBridgeService.protectedTexts()))) {
            throw BridgeException.guarded("clipboard_protected", "Protected clipboard content.");
        }
        return new JSONObject().put("outcome", "sent").put("action", "read").put("text", text);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        // One pixel that takes the focus and nothing else: a window as large as the screen takes long to draw,
        // and would keep the user's touches from the app below for as long as it waits.
        getWindow().setLayout(1, 1);
        getWindow().setGravity(Gravity.TOP | Gravity.START);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
        // A delayed launch must never claim a newer call.
        Request r = pending.get();
        if (r == null || !r.id.equals(getIntent().getStringExtra(REQUEST_ID)) || !pending.compareAndSet(r, null)) {
            finishAndRemoveTask();
            return;
        }
        request = r;
        r.opened = true;
        main.postAtTime(close, r.deadline);
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (!focused || handled || request == null) return;
        handled = true;
        readInFront();
    }

    private void readInFront() {
        boolean again = false;
        try {
            PhoneAccessibilityService ax = PhoneAccessibilityService.instance;
            if (request.cancelled || SystemClock.uptimeMillis() >= request.deadline) return;
            if (Prefs.isPaused(this)) throw BridgeException.guarded("paused", "DroidPod is paused on the phone.");
            if (ax == null) throw AccessibilityMonitor.disconnected(this);
            request.slow = again = !ax.guardBeside(getWindow().getDecorView());
            if (again) return;
            ax.guardInput(false);
            request.result = readFocused(this);
        } catch (BridgeException e) {
            request.error = e;
        } catch (Exception e) {
            request.error = unavailable("Could not read clipboard text.");
        } finally {
            if (again) {
                main.postDelayed(look, LOOK_MS);
            } else {
                request.done.countDown();
                finishAndRemoveTask();
            }
        }
    }

    @Override protected void onDestroy() {
        main.removeCallbacks(close);
        main.removeCallbacks(look);
        if (request != null) {
            request.closed.countDown();
            request.done.countDown();
        }
        super.onDestroy();
    }
}
