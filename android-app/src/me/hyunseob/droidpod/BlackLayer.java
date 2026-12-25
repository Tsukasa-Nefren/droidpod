package me.hyunseob.droidpod;

import android.accessibilityservice.AccessibilityService;
import android.annotation.TargetApi;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.hardware.HardwareBuffer;
import android.view.Display;
import android.view.SurfaceControl;
import android.view.View;

/**
 * Black above every window, for {@link BlackScreen}, whose window lies under it and takes the touches. While the
 * phone turns or folds, Android fades out windows like that one and shows the apps for a moment. This hangs on the
 * display itself and is larger than any, so nothing about it changes then.
 *
 * <p>From Android 15 on only: there the system takes it down when the service or its process ends. Android 14
 * would leave it up, and the phone black, until a restart. As long as the service is connected the system also keeps
 * every surface it was given, so there is one for that time, with nothing in it between two black screens.
 */
@TargetApi(35)
final class BlackLayer {
    private static final int SIDE = 256;
    private static final int COVER = 8192;
    private final SurfaceControl root = surface("DroidPod black screen");
    private SurfaceControl black;
    private SurfaceControl label;

    BlackLayer(AccessibilityService service) {
        new SurfaceControl.Transaction().setVisibility(root, true).apply();
        service.attachAccessibilityOverlayToDisplay(Display.DEFAULT_DISPLAY, root);
    }

    void cover() {
        black = surface("DroidPod black");
        label = surface("DroidPod black label");
        Bitmap tile = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888);
        tile.eraseColor(Color.BLACK);
        SurfaceControl.Transaction t = new SurfaceControl.Transaction();
        HardwareBuffer blackBuffer = put(t, black, tile);
        t.setScale(black, COVER / (float) SIDE, COVER / (float) SIDE)
                .reparent(black, root).setLayer(black, 0).setVisibility(black, true)
                .reparent(label, root).setLayer(label, 1).apply();
        blackBuffer.close();
    }

    private static SurfaceControl surface(String name) {
        return new SurfaceControl.Builder().setName(name).setOpaque(true).build();
    }

    /** @return to close once t is applied: the display holds on to it for as long as it shows it */
    private static HardwareBuffer put(SurfaceControl.Transaction t, SurfaceControl on, Bitmap picture) {
        HardwareBuffer buffer = picture.copy(Bitmap.Config.HARDWARE, false).getHardwareBuffer();
        t.setBuffer(on, buffer);
        return buffer;
    }

    /** Shows what view looks like now. */
    void draw(View view) {
        if (view.getWidth() <= 0 || view.getHeight() <= 0) return;
        Bitmap picture = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(picture);
        canvas.drawColor(Color.BLACK);
        view.draw(canvas);
        SurfaceControl.Transaction t = new SurfaceControl.Transaction();
        HardwareBuffer buffer = put(t, label, picture);
        t.setVisibility(label, true).apply();
        buffer.close();
    }

    void move(float x, float y) {
        new SurfaceControl.Transaction().setPosition(label, Math.round(x), Math.round(y)).apply();
    }

    void uncover() {
        new SurfaceControl.Transaction().reparent(black, null).reparent(label, null).apply();
        black.release();
        label.release();
    }
}
