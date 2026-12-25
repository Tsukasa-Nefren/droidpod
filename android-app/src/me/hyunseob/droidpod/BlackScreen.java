package me.hyunseob.droidpod;

import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Region;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Display;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** A single owner-started session. Never holds or wakes the display. Android 13+. */
final class BlackScreen extends FrameLayout {
    private static final long STEP_MS = 30_000;
    private static final long PASS_MS = 500;
    private static final long HANG_MS = 5000;
    private final PhoneAccessibilityService service;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LinearLayout label;
    private final TextView status;
    private final GestureDetector taps;
    /** What really covers the display where Android allows it; else this window does. */
    private BlackLayer layer;
    private boolean labelChanged = true;
    private int position = 3;
    private volatile Pass pass;
    /** The last one, open or not. Of the serialized input thread. */
    private volatile Pass last;
    private volatile boolean removed;
    private final AudioManager.OnModeChangedListener audioMode = this::onAudioMode;

    BlackScreen(PhoneAccessibilityService service) {
        super(service);
        this.service = service;
        setBackgroundColor(Color.BLACK);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        label = new LinearLayout(service);
        label.setOrientation(LinearLayout.VERTICAL);
        label.setGravity(Gravity.CENTER);
        status = line(16, 0xff989898);
        status.setMaxLines(2);
        status.setEllipsize(TextUtils.TruncateAt.END);
        setOwner(null);
        TextView hint = line(13, 0xff818181);
        hint.setText(R.string.black_screen_hint);
        hint.setPadding(0, (int) (12 * getResources().getDisplayMetrics().density), 0, 0);
        addView(label, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        taps = new GestureDetector(service, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onDoubleTapEvent(MotionEvent e) {
                if (e.getActionMasked() == MotionEvent.ACTION_UP) service.closeBlackScreen(BlackScreen.this, true);
                return true;
            }
        });
        taps.setIsLongpressEnabled(false);
    }

    private TextView line(int size, int color) {
        TextView text = new TextView(getContext());
        text.setGravity(Gravity.CENTER);
        text.setTextSize(size);
        text.setTextColor(color);
        label.addView(text);
        return text;
    }

    /** @param owner the agent at work, or null when none is */
    void setOwner(String owner) {
        String text = owner == null ? getResources().getString(R.string.black_screen_idle)
                : getResources().getString(R.string.overlay_controlling, owner);
        if (text.contentEquals(status.getText())) return;
        status.setText(text);
        labelChanged = true;
        status.requestLayout();
    }

    private final Runnable shift = new Runnable() {
        @Override public void run() {
            if (service.blackScreen != BlackScreen.this) return;
            position = (position + 1) % 7;
            moveLabel();
            main.postDelayed(this, STEP_MS);
        }
    };

    private void moveLabel() {
        // Spread the entire group across the panel, leaving the edges clear in landscape too.
        label.setTranslationX((getWidth() - label.getWidth()) * (((position * 3 + 1) % 7) - 3) / 12f);
        label.setTranslationY((getHeight() - label.getHeight()) * (((position * 5 + 2) % 7) - 3) / 10f);
        if (layer != null) layer.move(label.getX(), label.getY());
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (layer != null && labelChanged) {
            labelChanged = false;
            layer.draw(label);
        }
        moveLabel();
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        labelChanged = true; // the other display of a fold can have another density
        // A region for the old orientation could leave a whole strip uncovered.
        if (pass != null) {
            pass.intercepted = true;
            pass.restore();
        } else if (oldW != 0 && oldH != 0) {
            coverAll();
        }
    }

    void show() {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                // An opaque one would count as what the screen shows: an app that keeps the screen on would not any more.
                PixelFormat.TRANSLUCENT);
        lp.setTitle(AgentOverlay.WINDOW_TITLE);
        lp.setFitInsetsTypes(0);
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        lp.windowAnimations = 0;
        service.getSystemService(WindowManager.class).addView(this, lp);
        if (Build.VERSION.SDK_INT >= 35) {
            try {
                if (service.blackLayer == null) service.blackLayer = new BlackLayer(service);
                service.blackLayer.cover();
                layer = service.blackLayer;
            } catch (RuntimeException unavailable) {
                // The window is black as well.
            }
        }
        service.getSystemService(AudioManager.class).addOnModeChangedListener(service.getMainExecutor(), audioMode);
        main.postDelayed(shift, STEP_MS);
        Thread watch = new Thread(this::watch, "black screen");
        watch.setDaemon(true);
        watch.start();
    }

    /**
     * Should the main thread hang, no tap, key or power button would bring the phone back: the black lies over the
     * lock screen as well. Android takes it away with the process and starts the service again.
     */
    private void watch() {
        try {
            for (int missed = 0; !removed; ) {
                CountDownLatch alive = new CountDownLatch(1);
                // Before what waits there: a row of slow messages, each of which ends, is no hang, and a touch gets its turn between them.
                main.postAtFrontOfQueue(alive::countDown);
                if (!alive.await(HANG_MS, TimeUnit.MILLISECONDS)) {
                    // Twice, so that a phone that stood still as a whole gets a chance to go on.
                    if (++missed == 2) Process.killProcess(Process.myPid());
                    continue;
                }
                missed = 0;
                Thread.sleep(HANG_MS);
            }
        } catch (InterruptedException ended) {
            // Nobody interrupts it.
        }
    }

    void remove() {
        removed = true;
        main.removeCallbacks(shift);
        try {
            service.getSystemService(AudioManager.class).removeOnModeChangedListener(audioMode);
        } catch (IllegalArgumentException neverShown) {
            // show() failed before Android got the listener.
        }
        try {
            service.getSystemService(WindowManager.class).removeViewImmediate(this);
        } catch (IllegalArgumentException alreadyRemoved) {
            // Android may have taken the service window down first.
        }
        if (layer != null) layer.uncover();
        layer = null;
    }

    /** Somebody who does not know the double tap must be able to answer the phone. */
    private void onAudioMode(int mode) {
        if (mode == AudioManager.MODE_RINGTONE || mode == AudioManager.MODE_IN_CALL) service.closeBlackScreen(this, true);
    }

    // Android gives the window its id only here, a frame after show().
    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        service.curtainAttached(this, windowId());
    }

    /** The id Android lists this window with, or -1. */
    int windowId() {
        AccessibilityNodeInfo node = createAccessibilityNodeInfo();
        return node == null ? -1 : node.getWindowId();
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        // A gesture that Android routed back to us must never count as the owner's double tap.
        if (event.getDeviceId() < 0 || (event.getDevice() != null && event.getDevice().isVirtual())
                || (pass != null && pass.isStart((int) event.getX(), (int) event.getY()))) {
            if (pass != null) pass.intercepted = pass.caught = true;
        } else {
            taps.onTouchEvent(event);
        }
        return true;
    }

    // Android chooses a touch target on DOWN. Allow only the exact start pixels of a
    // dispatched gesture through, not a whole swipe path or a screen-wide time window.
    static Region touchRegion(int width, int height, int slack, int... starts) {
        Region region = new Region(0, 0, width, height);
        for (int i = 0; i < starts.length; i += 2) {
            int x = starts[i], y = starts[i + 1];
            region.op(x - slack, y - slack, x + 1 + slack, y + 1 + slack, Region.Op.DIFFERENCE);
        }
        return region;
    }

    /** Where the picture is scaled to the display (a lower resolution in the settings), a hole of one pixel is rounded away. */
    private int slack() {
        Point size = new Point();
        getDisplay().getRealSize(size);
        Display.Mode mode = getDisplay().getMode();
        return size.equals(mode.getPhysicalWidth(), mode.getPhysicalHeight())
                || size.equals(mode.getPhysicalHeight(), mode.getPhysicalWidth()) ? 0 : 1;
    }

    private void coverAll() {
        try {
            if (getRootSurfaceControl() == null) return;
            // A null region can leave the previous holes in the input dispatcher until
            // unrelated window damage. Publish an explicit full region and a new frame.
            getRootSurfaceControl().setTouchableRegion(new Region(0, 0, getWidth(), getHeight()));
            invalidate();
        } catch (RuntimeException unavailable) {
            service.dismissBlackScreen(this);
        }
    }

    /**
     * Called on the serialized input thread. Restore on rejection, cancellation and timeout too.
     *
     * @return null when the session ended meanwhile, so that nothing is in the way any more
     */
    Pass allow(int... starts) throws BridgeException {
        Pass before = last;
        // Android reports the region late. What is open there can still be the way of the last gesture, closed since.
        if (before != null && before.startsAtOneOf(starts) && !awaitRegion(false, starts, () -> true)) {
            if (service.blackScreen == null) return null;
            throw notRouted();
        }
        Pass next = last = new Pass(starts);
        CountDownLatch ready = new CountDownLatch(1);
        main.post(() -> {
            if (next.closed || service.blackScreen != this || getRootSurfaceControl() == null || !isLaidOut()) {
                ready.countDown();
                return;
            }
            pass = next;
            try {
                getRootSurfaceControl().setTouchableRegion(touchRegion(getWidth(), getHeight(), slack(), starts));
                invalidate();
            } catch (RuntimeException unavailable) {
                next.restore();
                ready.countDown();
                return;
            }
            // setTouchableRegion takes effect during layout. Wait through a traversal.
            postOnAnimation(() -> postOnAnimation(ready::countDown));
        });
        try {
            // A frame callback can precede the actual window update on high-refresh displays.
            if (ready.await(PASS_MS, TimeUnit.MILLISECONDS)
                    && awaitRegion(true, starts, () -> pass == next && !next.intercepted)) return next;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        next.close();
        if (service.blackScreen == null) return null;
        throw notRouted();
    }

    static BridgeException notRouted() {
        return BridgeException.notSent("gesture_rejected", "Black screen could not route the gesture.");
    }

    /** Waits until Android reports the starts as open, or as covered. */
    private boolean awaitRegion(boolean open, int[] starts, BooleanSupplier wanted) {
        long deadline = SystemClock.uptimeMillis() + PASS_MS;
        try {
            while (service.blackScreen == this && wanted.getAsBoolean() && SystemClock.uptimeMillis() < deadline) {
                if (service.curtainIsOpen(starts) == open) return true;
                Thread.sleep(10);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException unavailable) {
            // No confirmed window region, so no gesture.
        }
        return false;
    }

    final class Pass implements AutoCloseable {
        private final int[] starts;
        private volatile boolean closed;
        volatile boolean intercepted;
        /** The touch came here instead of to the app. */
        volatile boolean caught;

        Pass(int[] starts) {
            this.starts = starts;
        }

        boolean canDispatch() {
            return service.blackScreen == BlackScreen.this && pass == this && !closed && !intercepted;
        }

        boolean isStart(int x, int y) {
            for (int i = 0; i < starts.length; i += 2) {
                if (Math.abs(starts[i] - x) <= 1 && Math.abs(starts[i + 1] - y) <= 1) return true;
            }
            return false;
        }

        private boolean startsAtOneOf(int[] points) {
            for (int i = 0; i < points.length; i += 2) {
                if (isStart(points[i], points[i + 1])) return true;
            }
            return false;
        }

        private void restore() {
            if (pass != this) return;
            pass = null;
            coverAll();
        }

        @Override public void close() {
            closed = true;
            main.post(this::restore);
        }
    }
}
