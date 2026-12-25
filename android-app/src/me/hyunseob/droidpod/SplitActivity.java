package me.hyunseob.droidpod;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * An empty, see-through activity that opens two apps side by side. Android puts an
 * app into the other half of the screen only when an activity asks for it
 * (FLAG_ACTIVITY_LAUNCH_ADJACENT), never a service, and shares the screen between
 * that app and the one on top. So this activity opens the first app over itself and
 * waits underneath until the caller has seen that app in front. Then it opens a second
 * one of its kind in the other half, which opens the second app right there, and both are gone.
 *
 * <p>Unless the screen is shared already, the app is not asked for with that flag itself: Android
 * takes it for a new one unless the very same intent opened it before, and shows an empty start page instead of the page a link,
 * a notification or its icon led to. Without the flag it brings back what is open.
 *
 * <p>An app that is on the screen already, alone or in a part of it, is not started again: that would
 * cover a page it shows for a link with its start page. The activity goes behind it instead, and goes on
 * with the second app as soon as it is out of sight: Android 17 makes no split before that, and Android soon
 * removes a task that nobody can see.
 *
 * <p>When the screen is already shared, "the other half" always means the same one of the
 * two halves, even if the app that is to stay is in it. Only for an activity inside that half
 * it means the opposite one. So then the second activity looks which app it landed on, and asks in
 * place of the first. One UI puts even the first activity into a half then, where it can ask right away.
 *
 * <p>{@link RpcDispatcher} opens it, nothing outside the app can. Each one serves the
 * request it was started for, takes nothing from its intent, and does nothing without
 * a request, after the call that made it has ended, or once DroidPod is paused.
 */
public final class SplitActivity extends Activity {
    /** Never stays longer than this, even if the caller is gone: longer than any call that opens an app. */
    private static final long MAX_MS = 20_000;
    /** How long the second activity may take to come up before the first one asks after all. */
    private static final long SCOUT_MS = 1_500;
    /** How long the bounds of a new activity can still be those of the whole screen when Android puts it into a half. */
    private static final long PLACE_MS = 200;
    /** How long going behind the first app may take before this activity asks for the second one all the same. */
    private static final long BEHIND_MS = 1_000;

    /** One call that wants two apps next to each other, and how far it has come. */
    static final class Request {
        private final Intent first;
        private final Intent second;
        private final InputPauseGuard pause;
        /** Whether the first app is on the screen already, alone or in the part {@link #kept}, and stays as it is. */
        private volatile boolean inFront;
        /** Opens once another activity covers this one, which is the first app or what it shows first. */
        private final CountDownLatch covered = new CountDownLatch(1);
        /** Opens once Android was asked for the second app, or it is clear that it will not be. */
        private final CountDownLatch answered = new CountDownLatch(1);
        /** Opens when the activity that took this request is gone again. */
        private final CountDownLatch closed = new CountDownLatch(1);
        private volatile SplitActivity host;
        private volatile SplitActivity scout;
        /** The part of the screen the first app has when the screen is shared already, otherwise null. */
        private volatile Rect kept;
        private volatile RuntimeException refused;
        private volatile boolean openedFirst;
        private volatile boolean scouted;
        /** The second app is asked for with the flag itself, as before Android 13: the other way of {@link RpcDispatcher}. */
        private volatile boolean direct;
        /** Android was asked that way. Not when the first app is in a part of the screen: then there is one way only. */
        private volatile boolean askedDirectly;
        /** The second activity opened the second app in its half, without the flag. */
        private volatile boolean fromItsHalf;
        private volatile boolean asked;
        private volatile boolean withdrawn;

        /**
         * @param inFront the first app is on the screen already and is not to be started
         * @param kept the part of the screen it has there, or null when it has the screen for itself
         */
        Request(Intent first, Intent second, InputPauseGuard pause, boolean inFront, Rect kept) {
            this.first = first;
            this.second = second;
            this.pause = pause;
            this.inFront = inFront;
            this.kept = kept;
        }

        Request direct() {
            direct = true;
            return this;
        }

        /** Whether the second app was opened from the other half, the way that no One UI phone was seen to take. */
        boolean openedFromItsHalf() {
            return fromItsHalf;
        }

        /** Whether the second app was asked for {@link #direct directly}. */
        boolean openedDirectly() {
            return askedDirectly;
        }

        /** Whether the first app stayed as it was, so that the activity asks for the second one by itself. */
        boolean stayedInFront() {
            return inFront;
        }

        /** Waits until the activity has asked for the second app by itself. False when it did not get to it. */
        boolean awaitSecond(long maxMs) throws InterruptedException {
            return answered.await(Math.max(0, maxMs), TimeUnit.MILLISECONDS) && asked;
        }

        /** Waits until the first app is over the activity. False when that takes too long or it was not opened. */
        boolean awaitFirst(long maxMs) throws InterruptedException {
            return covered.await(Math.max(0, maxMs), TimeUnit.MILLISECONDS) && openedFirst;
        }

        /**
         * Has the activity ask Android for the second app. False when it did not get to it.
         *
         * @param kept the half the first app is in, or null when it has the screen for itself
         */
        boolean openSecond(Rect kept, long maxMs) throws InterruptedException {
            SplitActivity activity = host;
            if (activity == null) return false;
            this.kept = kept;
            activity.main.post(activity::goOn);
            return awaitSecond(maxMs);
        }

        /** Whether the first app is opened from here on: once {@link #end} has run, this no longer changes. */
        private synchronized boolean claimFirst() {
            return openedFirst = !withdrawn;
        }

        /** Whether Android took the start of the first app, or let it stay in front. */
        boolean openedFirst() {
            return openedFirst;
        }

        /** What Android said when it refused one of the two starts, or null. */
        RuntimeException refusal() {
            return refused;
        }

        /** Ends the request: nothing is opened for it any more, and its activities go away. */
        void end() {
            synchronized (this) {
                withdrawn = true;
            }
            pending.compareAndSet(this, null);
            for (SplitActivity activity : new SplitActivity[]{host, scout}) {
                if (activity != null) activity.main.post(activity.close);
            }
        }

        boolean awaitClosed(long maxMs) throws InterruptedException {
            return host == null || closed.await(maxMs, TimeUnit.MILLISECONDS);
        }
    }

    /** The request that the next activity to come up takes. */
    private static final AtomicReference<Request> pending = new AtomicReference<>();

    private final Handler main = new Handler(Looper.getMainLooper());
    // Not finish(): that would leave an empty task behind each time.
    private final Runnable close = this::finishAndRemoveTask;
    private Request request;
    private boolean opened;

    static void open(Context ctx, Request request) {
        pending.set(request);
        Intent host = own(ctx);
        // Behind the home screen Android removes a task at once that the recent apps leave out, and with it
        // the activity that is to ask. This one is in that list until it is closed, a second or two later.
        if (request.inFront) host.removeFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
        ctx.startActivity(host);
    }

    private static Intent own(Context ctx) {
        return new Intent(ctx, SplitActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK
                        | Intent.FLAG_ACTIVITY_NO_ANIMATION | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        request = pending.getAndSet(null);
        main.postDelayed(close, MAX_MS);
        if (request == null) return;
        if (request.host == null) request.host = this;
        else request.scout = this;
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (opened) return;
        opened = true;
        if (!mayAsk()) finishAndRemoveTask();
        else if (request.scout == this && request.kept == null && !isInMultiWindowMode()) main.postDelayed(this::askFromHere, PLACE_MS);
        else if (request.scout == this) askFromHere();
        else if (request.inFront && request.kept != null) main.postDelayed(this::joinSplit, PLACE_MS);
        else if (request.claimFirst()) request.openedFirst = goBehind() || ask(request.first);
    }

    /** The first app has a part of the screen already, and the second one is to come next to it. */
    private void joinSplit() {
        if (!mayAsk() || !request.claimFirst()) {
            finishAndRemoveTask();
        } else if (isInMultiWindowMode() || !Rect.intersects(bounds(), request.kept)) {
            askFromHere();
            request.covered.countDown();
        } else {
            request.openedFirst = goBehind() || ask(request.first);
        }
    }

    private boolean goBehind() {
        return request.inFront && (request.inFront = moveTaskToBack(true));
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (request == null || !opened) return;
        if (request.inFront && request.openedFirst && request.scout != this) {
            if (request.kept == null) main.postDelayed(this::goOn, BEHIND_MS);
            else if (!request.asked) sendScout();
        }
        request.covered.countDown();
    }

    @Override
    protected void onStop() {
        super.onStop();
        // Android 17 makes no split when it is asked while this activity still goes behind the first app.
        if (request != null && request.inFront && request.openedFirst && request.scout != this && request.kept == null) {
            goOn();
        }
    }

    private boolean mayAsk() {
        return request != null && !request.withdrawn && !request.pause.stale(this);
    }

    private boolean ask(Intent app) {
        try {
            startActivity(app);
            return true;
        } catch (RuntimeException e) {
            request.refused = e;
            finishAndRemoveTask();
            return false;
        }
    }

    private void askForSecond() {
        if (mayAsk() && !request.asked && ask(request.second)) request.asked = true;
        request.answered.countDown();
        request.end();
    }

    /** To the second app, now that the first one is where it is to be. */
    private void goOn() {
        // Only since Android 13 an app that is opened from one half is sure to come up in that half.
        if (request.kept == null && (request.direct || Build.VERSION.SDK_INT < 33)) {
            request.askedDirectly = request.direct;
            askForSecond();
        } else {
            sendScout();
        }
    }

    private void sendScout() {
        if (mayAsk() && !request.asked) {
            if (request.scouted) return;
            request.scouted = true;
            pending.set(request);
            if (ask(own(this).addFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT))) {
                main.postDelayed(this::askForSecond, SCOUT_MS);
                return;
            }
        }
        request.answered.countDown();
    }

    private Rect bounds() {
        if (Build.VERSION.SDK_INT < 30) return request.kept; // it does not tell yet
        return getWindowManager().getCurrentWindowMetrics().getBounds();
    }

    /**
     * Runs in the half Android gives to a second app: that is the right one unless the first app is in it.
     * Asked from outside of both halves, Android puts the second app there wherever it was before. Asked
     * from here, it would leave one that is hidden behind the first app in that half, over the first app.
     * A first app that had the screen for itself has nothing behind it in its half.
     */
    private void askFromHere() {
        SplitActivity host = request.host;
        if (request.kept == null && isInMultiWindowMode()) {
            request.fromItsHalf = true;
            request.second.removeFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT);
            askForSecond();
        } else if (request.kept != null && Rect.intersects(bounds(), request.kept)) {
            askForSecond();
        } else if (host != this && !host.isFinishing() && !host.isDestroyed()) {
            host.askForSecond();
        } else {
            request.second.removeFlags(Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT);
            askForSecond();
        }
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        if (request != null && request.scout != this) {
            request.covered.countDown();
            request.answered.countDown();
            request.closed.countDown();
        }
        super.onDestroy();
    }
}
