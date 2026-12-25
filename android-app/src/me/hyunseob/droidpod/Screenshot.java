package me.hyunseob.droidpod;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.util.Base64;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.json.JSONObject;

/** One delivered JPEG. Store only its mapping to the display, never its pixels. */
final class Screenshot {
    static final int DEFAULT_MAX_WIDTH = 720;
    /** The whole inner display is twice as wide as the cover one, so 720 pixels would blur its text. */
    static final int INNER_DEFAULT_MAX_WIDTH = 1080;
    /** One image pixel for every pixel of the inner display. */
    static final int MAX_WIDTH_LIMIT = FoldDisplay.INNER_WIDTH;
    private static final int MAX_CROP_HEIGHT = 2400;
    /** Display and window state a screenshot's coordinates belong to. */
    static final class ScreenContext {
        final int width, height, rotation, windowId;
        final String fgPkg;
        /** Where the window is, or null when that is not known. */
        final Rect bounds;

        ScreenContext(int width, int height, int rotation, String fgPkg, int windowId) {
            this(width, height, rotation, fgPkg, windowId, null);
        }

        ScreenContext(int width, int height, int rotation, String fgPkg, int windowId, Rect bounds) {
            this.width = width;
            this.height = height;
            this.rotation = rotation;
            this.fgPkg = fgPkg == null || fgPkg.isEmpty() ? null : fgPkg;
            this.windowId = windowId;
            this.bounds = bounds;
        }

        static ScreenContext sizeOnly(int width, int height) {
            return new ScreenContext(width, height, 0, null, -1);
        }
    }

    private static final Set<String> SHOT_KEYS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "max_width", "quality", "grid", "grid_step", "center_x", "center_y", "zoom",
            "coord_space", "screenshot_id", "crop", "window")));
    private static final Set<String> CROP_KEYS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "x", "y", "width", "height", "coord_space", "screenshot_id")));
    final String id = UUID.randomUUID().toString();
    /** The on-screen keyboard was open. */
    volatile boolean keyboard;
    final int screenWidth, screenHeight, width, height, step, rotation, windowId;
    final String fgPkg;
    private final Rect bounds;
    private final int left, top, regionWidth, regionHeight;
    private final boolean cropped;
    final String caller;

    private Screenshot(ScreenContext ctx, int maxWidth, Rect region, int gridStep, String caller) {
        screenWidth = ctx.width;
        screenHeight = ctx.height;
        rotation = ctx.rotation;
        fgPkg = ctx.fgPkg;
        windowId = ctx.windowId;
        bounds = ctx.bounds;
        this.caller = caller;
        cropped = region != null;
        left = cropped ? region.left : 0;
        top = cropped ? region.top : 0;
        regionWidth = cropped ? region.width() : ctx.width;
        regionHeight = cropped ? region.height() : ctx.height;
        int limit = Math.max(240, Math.min(maxWidth, MAX_WIDTH_LIMIT));
        // Unlike a full screen, a crop can be enlarged. Bound both dimensions before
        // allocating a bitmap, including a request for a one-pixel-wide vertical strip.
        double scale = Math.min((double) limit / regionWidth,
                cropped ? (double) MAX_CROP_HEIGHT / regionHeight : 1.0);
        width = Math.max(1, (int) Math.round(regionWidth * scale));
        height = Math.max(1, (int) Math.round(regionHeight * scale));
        step = gridStep == -1 ? autoStep() : gridStep;
    }

    private static int integer(JSONObject o, String key, int min, int max) throws BridgeException {
        Object v = o.opt(key);
        if (v instanceof Number) {
            double n = ((Number) v).doubleValue();
            if (n >= min && n <= max && n == (int) n) return (int) n;
        }
        throw BridgeException.failed("invalid_args", key + " must be an integer from " + min + " to " + max + ".");
    }

    static Screenshot create(int w, int h, JSONObject p, Screenshot last) throws BridgeException {
        return create(ScreenContext.sizeOnly(w, h), p, last);
    }

    static Screenshot create(ScreenContext ctx, JSONObject p, Screenshot last) throws BridgeException {
        return create(ctx, p, last, null);
    }

    /** @param window bounds of the window p names, which is then all the picture may show; or null */
    static Screenshot create(ScreenContext ctx, JSONObject p, Screenshot last, Rect window) throws BridgeException {
        int w = ctx.width, h = ctx.height;
        // With coord_space window they count from its corner, also when that is off the screen; the picture ends at the edge.
        Rect whole = window;
        if (window != null) window = new Rect(window);
        if (window != null && !window.intersect(0, 0, w, h)) {
            throw BridgeException.failed("out_of_bounds", "The window is off the screen.");
        }
        PhoneAccessibilityService.validateOptions(p, SHOT_KEYS, false, "phone_screenshot", null);
        boolean wholeScreen = p.isNull("crop") && p.isNull("zoom") && p.isNull("center_x") && p.isNull("center_y");
        int maxWidth = PhoneAccessibilityService.boundedInt(p, "max_width",
                wholeScreen && window == null && FoldDisplay.isInner(w, h) ? INNER_DEFAULT_MAX_WIDTH : DEFAULT_MAX_WIDTH,
                240, MAX_WIDTH_LIMIT, false);
        PhoneAccessibilityService.boundedInt(p, "quality", 75, 30, 95, false);
        boolean grid = p.optBoolean("grid", !p.isNull("grid_step"));
        if (!grid && !p.isNull("grid_step")) {
            throw BridgeException.failed("invalid_args", "grid_step conflicts with grid:false.");
        }
        int step = !p.isNull("grid_step") ? integer(p, "grid_step", 10, 200) : grid ? -1 : 0;
        Rect region = null;
        if (!p.isNull("zoom") || !p.isNull("center_x") || !p.isNull("center_y")) {
            if (!p.isNull("crop")) {
                throw BridgeException.failed("invalid_args", "Use either crop or center_x, center_y and zoom.");
            }
            region = centeredRegion(ctx, p, last, window, whole);
        } else if (!p.isNull("coord_space") || !p.isNull("screenshot_id")) {
            throw BridgeException.failed("invalid_args", "Use center_x, center_y and zoom or put coord_space and screenshot_id inside crop.");
        } else if (!p.isNull("crop")) {
            JSONObject c = p.optJSONObject("crop");
            if (c == null) throw BridgeException.failed("invalid_args", "crop needs x, y, width and height.");
            PhoneAccessibilityService.validateOptions(c, CROP_KEYS, false, "phone_screenshot.crop", null);
            boolean inWindow = inWindow(c, window);
            boolean image = !inWindow && forCoordinates(last, p, c, ctx) != null;
            if (window != null && !image) {
                return new Screenshot(ctx, maxWidth, cropIn(window, c, whole, inWindow), step,
                        p.optString(RpcDispatcher.PARAM_CALLER_ID, ""));
            }
            int maxX = image ? last.width : w;
            int maxY = image ? last.height : h;
            int x = integer(c, "x", 0, maxX - 1), y = integer(c, "y", 0, maxY - 1);
            int right = x + integer(c, "width", 1, maxX - x);
            int bottom = y + integer(c, "height", 1, maxY - y);
            // Round the two edges outwards. Always recapture the original display,
            // even for a crop of a previous crop (no accumulated JPEG/grid artifacts).
            region = image ? new Rect(
                    last.left + (int) ((long) x * last.regionWidth / last.width),
                    last.top + (int) ((long) y * last.regionHeight / last.height),
                    last.left + (int) Math.ceil((double) right * last.regionWidth / last.width),
                    last.top + (int) Math.ceil((double) bottom * last.regionHeight / last.height))
                    : new Rect(x, y, right, bottom);
            if (window != null) {
                // The edges were rounded outwards: along the edge of the window that is a pixel or two too much.
                int dx = last.regionWidth / last.width + 2, dy = last.regionHeight / last.height + 2;
                if (!new Rect(window.left - dx, window.top - dy, window.right + dx, window.bottom + dy).contains(region)
                        || !region.intersect(window)) throw outside("crop", window, whole, false);
            }
        } else if (window != null) {
            region = window;
        }
        return new Screenshot(ctx, maxWidth, region, step,
                p.optString(RpcDispatcher.PARAM_CALLER_ID, ""));
    }

    /**
     * @param window what is on the screen of the window with the bounds whole
     * @param inWindow the refused coordinates count from the corner of whole, not from that of the screen
     */
    private static BridgeException outside(String what, Rect window, Rect whole, boolean inWindow) {
        if (window.equals(whole)) {
            return PhoneAccessibilityService.saysWhere(BridgeException.failed("out_of_bounds",
                    what + " is outside the " + window.width() + "x" + window.height() + " window."), whole);
        }
        int dx = inWindow ? whole.left : 0, dy = inWindow ? whole.top : 0;
        return PhoneAccessibilityService.saysWhere(BridgeException.failed("out_of_bounds", what
                + " is outside the part of the window on the screen (x "
                + (window.left - dx) + " to " + (window.right - dx) + ", y "
                + (window.top - dy) + " to " + (window.bottom - dy) + (inWindow ? ")." : " in screen pixels).")), whole);
    }

    /** Whether coords counts from the corner of the window. */
    private static boolean inWindow(JSONObject coords, Rect window) throws BridgeException {
        if (window == null || !"window".equals(coords.optString("coord_space"))) return false;
        if (coords.isNull("screenshot_id")) return true;
        throw BridgeException.failed("invalid_args", "A screenshot_id requires coord_space screenshot.");
    }

    /** The crop c of a window, counted from the corner of whole or, unless inWindow, in pixels of the screen. */
    private static Rect cropIn(Rect window, JSONObject c, Rect whole, boolean inWindow) throws BridgeException {
        int x = integer(c, "x", Integer.MIN_VALUE, Integer.MAX_VALUE), y = integer(c, "y", Integer.MIN_VALUE, Integer.MAX_VALUE);
        int width = integer(c, "width", 1, Integer.MAX_VALUE), height = integer(c, "height", 1, Integer.MAX_VALUE);
        long left = (long) x + (inWindow ? whole.left : 0), top = (long) y + (inWindow ? whole.top : 0);
        if (left < window.left || top < window.top || left + width > window.right || top + height > window.bottom) {
            throw outside("crop", window, whole, inWindow);
        }
        return new Rect((int) left, (int) top, (int) left + width, (int) top + height);
    }

    // Zoom relative to the source viewport, measuring the new bounds in real pixels.
    // At an edge shift the whole rectangle inward to keep the scale constant.
    // With a window the viewport is that window, or what the last picture showed of it.
    private static Rect centeredRegion(ScreenContext ctx, JSONObject p, Screenshot last, Rect window, Rect whole)
            throws BridgeException {
        int w = ctx.width, h = ctx.height;
        Object value = p.opt("zoom");
        double zoom = value instanceof Number ? ((Number) value).doubleValue() : 0;
        if (!(zoom >= 1 && zoom <= 16) || p.isNull("center_x") || p.isNull("center_y")) {
            throw BridgeException.failed("invalid_args", "Provide center_x, center_y and a zoom factor from 1 to 16.");
        }
        boolean inWindow = inWindow(p, window);
        Screenshot source = inWindow ? null : forCoordinates(last, p, p, ctx);
        boolean anywhere = window != null && source == null; // and then checked against the window
        int x = integer(p, "center_x", anywhere ? -w : 0, anywhere ? 2 * w : (source == null ? w : source.width) - 1);
        int y = integer(p, "center_y", anywhere ? -h : 0, anywhere ? 2 * h : (source == null ? h : source.height) - 1);
        int left = 0, top = 0;
        if (source != null) {
            int[] point = source.map(x, y);
            x = point[0];
            y = point[1];
            left = source.left;
            top = source.top;
            w = source.regionWidth;
            h = source.regionHeight;
        }
        if (window != null) {
            if (inWindow) {
                x += whole.left;
                y += whole.top;
            }
            Rect view = source == null ? new Rect(window) : new Rect(left, top, left + w, top + h);
            if (!window.contains(x, y) || !view.intersect(window)) throw outside("center", window, whole, inWindow);
            left = view.left;
            top = view.top;
            w = view.width();
            h = view.height();
        }
        int rw = Math.max(1, (int) Math.round(w / zoom));
        int rh = Math.max(1, (int) Math.round(h / zoom));
        int l = Math.max(left, Math.min(x - rw / 2, left + w - rw));
        int t = Math.max(top, Math.min(y - rh / 2, top + h - rh));
        return new Rect(l, t, l + rw, t + rh);
    }

    // The caller is always taken from the sealed request, never from the nested crop.
    // A null mapping denotes physical screen coordinates.
    static Screenshot forCoordinates(Screenshot last, JSONObject p, JSONObject coords, int w, int h)
            throws BridgeException {
        return forCoordinates(last, p, coords, ScreenContext.sizeOnly(w, h));
    }

    static Screenshot forCoordinates(Screenshot last, JSONObject p, JSONObject coords, ScreenContext ctx)
            throws BridgeException {
        String space = coords.isNull("coord_space") ? "screen" : coords.optString("coord_space");
        if ("screen".equals(space) && coords.isNull("screenshot_id")) return null;
        if (!"screenshot".equals(space)) {
            throw BridgeException.notSent("invalid_args",
                    "Use coord_space screen or screenshot. A screenshot_id requires coord_space screenshot.");
        }
        if (last == null || !last.caller.equals(p.optString(RpcDispatcher.PARAM_CALLER_ID, ""))) {
            throw BridgeException.notSent("no_screenshot", "Take a screenshot with this client first.");
        }
        last.checkContext(ctx);
        if (coords.optString("screenshot_id").startsWith("file_")) {
            throw BridgeException.notSent("invalid_args", "That is the file_id of a screenshot, for phone_files. screenshot_id is another value beside it.");
        }
        if (!coords.isNull("screenshot_id") && !last.id.equals(coords.opt("screenshot_id"))) {
            throw BridgeException.notSent("stale_screenshot", "A newer screenshot replaced this image.");
        }
        return last;
    }

    /** The part of the screen it shows. */
    Rect region() {
        return new Rect(left, top, left + regionWidth, top + regionHeight);
    }

    /** Whether the window this shows is somewhere else on the same screen now, so that its app has laid itself out anew. */
    boolean windowMoved(ScreenContext current) {
        return bounds != null && current.bounds != null && windowId == current.windowId && !bounds.equals(current.bounds)
                && current.width == screenWidth && current.height == screenHeight && current.rotation == rotation;
    }

    void checkContext(ScreenContext current) throws BridgeException {
        checkSize(current.width, current.height);
        if (current.rotation != rotation) {
            throw BridgeException.notSent("stale_screenshot", "The screen orientation changed since the screenshot.");
        }
        if (fgPkg != null && current.fgPkg != null && !fgPkg.equals(current.fgPkg)) {
            throw BridgeException.notSent("stale_screenshot", "The foreground app changed since the screenshot.");
        }
        if (windowId >= 0 && current.windowId >= 0 && windowId != current.windowId) {
            throw BridgeException.notSent("stale_screenshot", "The active window changed since the screenshot.");
        }
        if (windowMoved(current)) {
            throw BridgeException.notSent("stale_screenshot", "The window moved or was resized since the screenshot.");
        }
    }

    void checkSize(int w, int h) throws BridgeException {
        if (w != screenWidth || h != screenHeight) {
            throw BridgeException.notSent("stale_screenshot", "The screen size changed since the screenshot.");
        }
    }

    int[] map(int x, int y) throws BridgeException {
        if (x < 0 || y < 0 || x >= width || y >= height) {
            throw BridgeException.notSent("out_of_bounds", "Point outside the " + width + "x" + height + " screenshot.");
        }
        // Map crop pixels by their centers, including the final pixel of an enlargement.
        // Keep the original full-screen rounding for existing clients.
        if (cropped) {
            return new int[] {left + (int) ((x + .5) * regionWidth / width),
                    top + (int) ((y + .5) * regionHeight / height)};
        }
        return new int[] {(int) Math.round((double) x * screenWidth / width),
                (int) Math.round((double) y * screenHeight / height)};
    }

    private int autoStep() {
        return width < 360 ? 40 : width < 640 ? 50 : width < 900 ? 80 : width < 1400 ? 100 : 200;
    }

    boolean drawOnSource() {
        return step > 0 && !cropped && width == screenWidth;
    }

    /** The frame with black in place of bars. It recycles a frame that it had to replace by a copy. */
    static Bitmap blackOut(Bitmap frame, List<Rect> bars) {
        if (bars.isEmpty()) return frame;
        Bitmap out = frame;
        if (!frame.isMutable()) {
            out = frame.copy(Bitmap.Config.ARGB_8888, true);
            frame.recycle();
            if (out == null) throw new IllegalStateException("Cannot copy screenshot");
        }
        Canvas canvas = new Canvas(out);
        Paint black = new Paint();
        black.setColor(Color.BLACK);
        for (Rect bar : bars) canvas.drawRect(bar, black);
        return out;
    }

    /** One delivered JPEG: its bytes for {@link ImageStore}, and the response body that carries them. */
    static final class Encoded {
        final JSONObject result;
        final byte[] jpeg;

        Encoded(JSONObject result, byte[] jpeg) {
            this.result = result;
            this.jpeg = jpeg;
        }
    }

    /** The caller owns the software source. Only the destination needs to be mutable. */
    Encoded encode(Bitmap source, int quality) throws Exception {
        Bitmap image = source;
        ByteArrayOutputStream jpeg = new ByteArrayOutputStream();
        try {
            if (cropped || width != screenWidth) {
                image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                Rect src = new Rect(left, top, left + regionWidth, top + regionHeight);
                Paint sampling = new Paint();
                sampling.setFilterBitmap(width < regionWidth || height < regionHeight);
                new Canvas(image).drawBitmap(source, src, new Rect(0, 0, width, height), sampling);
            }
            if (step > 0) draw(new Canvas(image));
            if (!image.compress(Bitmap.CompressFormat.JPEG, Math.max(30, Math.min(quality, 95)), jpeg)) {
                throw new IllegalStateException("JPEG encoding failed");
            }
        } finally {
            if (image != source) image.recycle();
        }
        byte[] bytes = jpeg.toByteArray();
        JSONObject result = new JSONObject();
        result.put("screenshot_id", id);
        result.put("mime_type", "image/jpeg");
        result.put("base64", Base64.encodeToString(bytes, Base64.NO_WRAP));
        result.put("screen_width", screenWidth);
        result.put("screen_height", screenHeight);
        result.put("image_width", width);
        result.put("image_height", height);
        result.put("rotation", (rotation & 3) * 90);
        if (fgPkg != null) result.put("package", fgPkg);
        if (step > 0) result.put("grid", true).put("grid_step", step);
        if (cropped) {
            result.put("crop", new JSONObject().put("x", left).put("y", top)
                    .put("width", regionWidth).put("height", regionHeight).put("coord_space", "screen"));
        }
        return new Encoded(result, bytes);
    }

    private void draw(Canvas canvas) {
        Paint paint = new Paint();
        // Keep dense minor ticks legible without covering the target in numbers.
        int major = ((autoStep() + step - 1) / step) * step;
        for (int pass = 0; pass < 2; pass++) {
            for (int x = step; x < width; x += step) {
                linePaint(paint, x % major == 0, pass);
                canvas.drawLine(x + .5f, 0, x + .5f, height, paint);
            }
            for (int y = step; y < height; y += step) {
                linePaint(paint, y % major == 0, pass);
                canvas.drawLine(0, y + .5f, width, y + .5f, paint);
            }
        }
        paint.setAntiAlias(true);
        paint.setTextSize(width < 360 ? 11 : width < 640 ? 12 : width < 900 ? 14 : width < 1400 ? 16 : 24);
        paint.setFakeBoldText(true);
        label(canvas, paint, "0", 0, 0);
        for (int x = major; x < width; x += major) label(canvas, paint, Integer.toString(x), x, 0);
        for (int y = major; y < height; y += major) label(canvas, paint, Integer.toString(y), 0, y);
    }

    private static void linePaint(Paint paint, boolean major, int pass) {
        paint.setColor(pass == 0 ? (major ? 0x48000000 : 0x2c000000) : (major ? 0x85ffffff : 0x50ffffff));
        paint.setStrokeWidth(pass == 0 ? 3 : 1);
    }

    private void label(Canvas canvas, Paint p, String text, int x, int y) {
        float w = p.measureText(text) + 6, h = p.descent() - p.ascent() + 2;
        float left = x == 0 ? 0 : x - w / 2, top = y == 0 ? 0 : y - h / 2;
        if (left + w > width || top + h > height) return;
        p.setColor(0xce000000);
        canvas.drawRect(left, top, left + w, top + h, p);
        p.setColor(Color.WHITE);
        canvas.drawText(text, left + 3, top + 1 - p.ascent(), p);
    }
}
