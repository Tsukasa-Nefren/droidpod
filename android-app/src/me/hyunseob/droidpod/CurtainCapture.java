package me.hyunseob.droidpod;

import android.accessibilityservice.AccessibilityService;
import android.annotation.TargetApi;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Region;
import android.hardware.HardwareBuffer;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

/**
 * The screen behind the owner's black screen, where a picture of the display would be black: Android draws each
 * window it lists on its own, and they are laid over each other as they are on the screen. What it does not list
 * stays black: the wallpaper, and the app behind a dialog. Android 14+.
 */
@TargetApi(34)
final class CurtainCapture {
    /** The app itself hands out its window, so a busy one is late. */
    private static final long WAIT_MS = 4000;
    /**
     * Android up to 16 loses an answer when memory is cleaned up between the question and it ("consumer not
     * alive" in its log), so a late one is asked for again. More often than every 333 ms it refuses.
     */
    private static final long AGAIN_MS = 450;
    static final String OTHER_WAY = "The user's black screen is on, so every window is drawn by its app. Name the one you need "
            + "with window, or read phone_get_tree.";
    /** Narrower gaps are no window that is missing. */
    private static final int GAP_PX = 48;

    /** A frame as large as the display. */
    static final class Frame {
        final Bitmap bitmap;
        /** It was taken behind the black screen. */
        final boolean behind;
        /** The part of what was asked for that no window is drawn in, or null. */
        final Rect bare;

        Frame(Bitmap bitmap, boolean behind, Rect bare) {
            this.bitmap = bitmap;
            this.behind = behind;
            this.bare = bare;
        }
    }

    private final class Part implements AccessibilityService.TakeScreenshotCallback {
        final int window;
        final Rect place;
        private AccessibilityService.ScreenshotResult picture;
        private int refused;
        private boolean answered;

        Part(int window, Rect place) {
            this.window = window;
            this.place = place;
        }

        synchronized void ask() {
            if (!answered) service.takeScreenshotOfWindow(window, executor, this);
        }

        // Only keeps it: a copy made here could cost another window its answer, see AGAIN_MS.
        @Override public void onSuccess(AccessibilityService.ScreenshotResult result) {
            answer(result, 0);
        }

        @Override public void onFailure(int errorCode) {
            if (errorCode != AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) answer(null, errorCode);
        }

        private synchronized void answer(AccessibilityService.ScreenshotResult result, int errorCode) {
            if (answered) {
                close(result);
                return;
            }
            answered = true;
            picture = result;
            refused = errorCode;
            latch.countDown();
        }

        /** What comes later is not wanted any more. */
        synchronized void end() {
            if (answered && refused == 0) close(picture);
            answered = true;
            picture = null;
        }

        private void close(AccessibilityService.ScreenshotResult result) {
            HardwareBuffer buffer = result == null ? null : result.getHardwareBuffer();
            if (buffer != null) buffer.close();
        }

        synchronized boolean gone() {
            return refused == AccessibilityService.ERROR_TAKE_SCREENSHOT_INVALID_WINDOW;
        }

        /** Not for a secret window: that one is black in every picture. */
        synchronized boolean missing() {
            return !answered || refused != 0 && refused != AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW;
        }

        /** A dialog brings the room for its shadow along, the same on every side; an app in a size of its own is scaled. */
        synchronized void draw(Canvas canvas) {
            if (!answered || refused != 0) {
                Paint black = new Paint();
                black.setColor(Color.BLACK);
                canvas.drawRect(place, black);
                return;
            }
            Bitmap soft = service.softBitmap(picture);
            int dx = soft.getWidth() - place.width(), dy = soft.getHeight() - place.height();
            Rect at = new Rect(place);
            if (dx >= 0 && dy >= 0) {
                at.set(place.left - dx / 2, place.top - dy / 2, 0, 0);
                at.right = at.left + soft.getWidth();
                at.bottom = at.top + soft.getHeight();
            }
            canvas.drawBitmap(soft, null, at, new Paint(Paint.FILTER_BITMAP_FLAG));
            soft.recycle();
        }
    }

    private final PhoneAccessibilityService service;
    private final Executor executor;
    private final List<Part> parts = new ArrayList<>();
    private final CountDownLatch latch;
    private final Rect region;
    /** When Android was last asked for one. */
    long askedAt;

    /**
     * @param windows as Android lists them, topmost first
     * @param region the part of the screen that is wanted
     */
    CurtainCapture(PhoneAccessibilityService service, List<AccessibilityWindowInfo> windows, Rect region, Executor executor) {
        this.service = service;
        this.region = region;
        this.executor = executor;
        for (AccessibilityWindowInfo w : windows) {
            Rect place = place(w);
            if (Rect.intersects(place, region)) parts.add(new Part(w.getId(), place));
        }
        latch = new CountDownLatch(parts.size());
    }

    /** Where the window is drawn. What Android lists for it is only the part that takes touches, as with a keyboard. */
    private static Rect place(AccessibilityWindowInfo w) {
        Rect r = new Rect();
        AccessibilityNodeInfo root = Ask.root(w);
        if (root != null) root.getBoundsInScreen(r);
        if (r.isEmpty()) w.getBoundsInScreen(r);
        return r;
    }

    /**
     * @param last draws what there is, although a window was gone already
     * @return null when that is so and it is not the last time: look again what windows there are
     */
    Frame take(int width, int height, boolean last) throws Exception {
        try {
            long end = SystemClock.uptimeMillis() + WAIT_MS;
            do {
                askedAt = SystemClock.uptimeMillis();
                for (Part part : parts) part.ask();
            } while (!latch.await(AGAIN_MS, TimeUnit.MILLISECONDS) && SystemClock.uptimeMillis() < end);
            int missing = 0;
            for (Part part : parts) {
                if (!last && part.gone()) return null;
                if (part.missing()) missing++;
            }
            if (missing > 0 && missing == parts.size()) {
                throw BridgeException.failed(latch.getCount() > 0 ? "screenshot_timeout" : "screenshot_failed",
                        "No app on the screen handed out its window.").put("hint", OTHER_WAY);
            }
            Bitmap frame = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            frame.eraseColor(Color.BLACK);
            Canvas canvas = new Canvas(frame);
            Region bare = new Region(region);
            for (int i = parts.size() - 1; i >= 0; i--) {
                Part part = parts.get(i);
                part.draw(canvas);
                bare.op(part.place, part.missing() ? Region.Op.UNION : Region.Op.DIFFERENCE);
            }
            bare.op(region, Region.Op.INTERSECT);
            Rect gap = bare.getBounds();
            return new Frame(frame, true, gap.width() > GAP_PX && gap.height() > GAP_PX ? gap : null);
        } finally {
            for (Part part : parts) part.end();
        }
    }
}
