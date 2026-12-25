package me.hyunseob.droidpod;

import static org.junit.Assert.*;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Rect;
import android.os.SystemClock;
import android.util.Base64;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.GraphicsMode;

@RunWith(RobolectricTestRunner.class)
public class ScreenshotTest {
    @Test public void rejectsInvalidOptionsBeforeCapture() throws Exception {
        for (String json : new String[] {
                "{\"max_width\":239}", "{\"max_width\":1857}", "{\"quality\":29}", "{\"quality\":96}",
                "{\"grid\":null}", "{\"crop\":null}", "{\"quality\":\"75\"}",
                "{\"crop\":{\"x\":0,\"y\":0,\"width\":1,\"height\":1,\"coord_space\":null}}"}) {
            assertEquals(json, "invalid_args", assertThrows(BridgeException.class,
                    () -> Screenshot.create(1080, 2400, new JSONObject(json), null)).code);
        }
    }

    @Test public void geometryUsesFinalImagePixels() throws Exception {
        int[] size = {1080, 2401};
        for (int[] spec : new int[][] {{240,240,40}, {360,360,50}, {540,540,50},
                {720,720,80}, {1080,1080,100}}) {
            Screenshot shot = Screenshot.create(size[0], size[1], new JSONObject().put("grid", true).put("max_width", spec[0]), null);
            assertEquals(spec[1], shot.width);
            assertEquals(spec[2], shot.step);
            assertArrayEquals(new int[] {0, 0}, shot.map(0, 0));
            int[] last = shot.map(shot.width - 1, shot.height - 1);
            assertTrue(last[0] < size[0] && last[1] < size[1]);
            assertEquals("out_of_bounds", assertThrows(BridgeException.class,
                    () -> shot.map(shot.width, 0)).code);
            assertEquals("out_of_bounds", assertThrows(BridgeException.class,
                    () -> shot.map(0, -1)).code);
            assertEquals("stale_screenshot", assertThrows(BridgeException.class,
                    () -> shot.checkSize(2401, 1080)).code);
        }
        Screenshot landscape = Screenshot.create(2401, 1080, new JSONObject(), null);
        assertEquals(720, landscape.width);
        assertEquals(324, landscape.height);
        assertArrayEquals(new int[] {500, 333}, landscape.map(150, 100));
        Screenshot portraitDefault = Screenshot.create(1080, 2400, new JSONObject().put("grid", true), null);
        assertEquals(720, portraitDefault.width);
        assertEquals(1600, portraitDefault.height);
        assertEquals(80, portraitDefault.step);
    }

    @Test public void foldDisplaysUseTheirResolution() throws Exception {
        Screenshot inner = Screenshot.create(1856, 2160, new JSONObject(), null);
        assertEquals(1080, inner.width);
        assertEquals(1257, inner.height);
        Screenshot pixels = Screenshot.create(1856, 2160, new JSONObject().put("max_width", 1856).put("grid", true), null);
        assertEquals(1856, pixels.width);
        assertEquals(2160, pixels.height);
        assertEquals(200, pixels.step);
        assertArrayEquals(new int[] {1855, 2159}, pixels.map(1855, 2159));
        // One app of a split, or any other crop, keeps the smaller default.
        Screenshot half = Screenshot.create(1856, 2160, new JSONObject().put("crop", crop(928, 0, 928, 2160)), null);
        assertEquals(720, half.width);
        assertEquals(720, Screenshot.create(1856, 2160, zoom(900, 900, 2), null).width);
        // The cover display is narrower than the limit and is never enlarged.
        assertEquals(720, Screenshot.create(968, 2376, new JSONObject(), null).width);
        assertEquals(968, Screenshot.create(968, 2376, new JSONObject().put("max_width", 1856), null).width);
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void actualJpegHasContrastOnLightAndDarkBackgrounds() throws Exception {
        for (int color : new int[] {Color.BLACK, Color.WHITE}) {
            for (int width : new int[] {240, 540, 1080}) {
                Bitmap source = Bitmap.createBitmap(540, 960, Bitmap.Config.ARGB_8888);
                source.eraseColor(color);
                JSONObject args = new JSONObject().put("max_width", width);
                int quality = width == 240 ? 30 : width == 540 ? 75 : 95;
                JSONObject plain = Screenshot.create(540, 960, args, null).encode(source, quality).result;
                assertFalse(plain.has("grid") || plain.has("grid_step"));
                Screenshot shot = Screenshot.create(540, 960, args.put("grid", true), null);
                Screenshot.Encoded encoded = shot.encode(source, quality);
                JSONObject marked = encoded.result;
                assertTrue(marked.getBoolean("grid"));
                assertEquals(shot.step, marked.getInt("grid_step"));
                assertFalse(source.isRecycled());
                byte[] jpeg = Base64.decode(marked.getString("base64"), Base64.DEFAULT);
                assertArrayEquals("the saved bytes are the delivered JPEG", jpeg, encoded.jpeg);
                Bitmap image = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
                assertEquals(shot.width, image.getWidth());
                assertEquals(shot.height, image.getHeight());
                int x = shot.step, y = shot.step * 2 + 20;
                int bg = Color.red(image.getPixel(x + 15, y));
                int contrast = 0;
                for (int dx = -1; dx <= 1; dx++) {
                    contrast = Math.max(contrast, Math.abs(Color.red(image.getPixel(x + dx, y)) - bg));
                }
                assertTrue("edge contrast " + contrast, contrast > 20);
                source.recycle();
                image.recycle();
            }
        }
    }

    private static JSONObject crop(int x, int y, int width, int height) throws Exception {
        return new JSONObject().put("x", x).put("y", y).put("width", width).put("height", height);
    }

    private static JSONObject inWindow(JSONObject coords) throws Exception {
        return coords.put("coord_space", "window");
    }

    private static final int W = 2160, H = 1856;
    /** The right app of an uneven split. */
    private static Rect window() {
        return new Rect(750, 0, W, H);
    }

    private static Screenshot of(JSONObject p, Screenshot last) throws BridgeException {
        return Screenshot.create(new Screenshot.ScreenContext(W, H, 0, null, -1), p, last, window());
    }

    /** What the picture shows of the screen: left, top, right, bottom. */
    private static String shows(Screenshot shot) throws Exception {
        Bitmap screen = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888);
        JSONObject c = shot.encode(screen, 30).result.getJSONObject("crop");
        screen.recycle();
        return c.getInt("x") + "," + c.getInt("y") + "," + (c.getInt("x") + c.getInt("width")) + ","
                + (c.getInt("y") + c.getInt("height"));
    }

    private static void outside(JSONObject p, Screenshot last) {
        assertEquals(p.toString(), "out_of_bounds", assertThrows(BridgeException.class, () -> of(p, last)).code);
    }

    @Test public void aWindowIsTheSourceOfItsZoom() throws Exception {
        assertEquals("750,0,2160,1856", shows(of(new JSONObject(), null)));
        assertEquals(720, of(new JSONObject(), null).width);
        assertEquals("750,0,2160,1856", shows(of(inWindow(zoom(10, 10, 1)), null)));
        // Twice as large as the window, not as the screen, and moved inwards at the edges.
        assertEquals("750,136,1455,1064", shows(of(inWindow(zoom(200, 600, 2)), null)));
        for (JSONObject p : new JSONObject[] {zoom(950, 600, 2), zoom(950, 600, 2).put("coord_space", "screen")}) {
            assertEquals("750,136,1455,1064", shows(of(p, null)));
        }
        assertEquals("1455,928,2160,1856", shows(of(zoom(2159, 1855, 2).put("coord_space", "screen"), null)));
        for (JSONObject p : new JSONObject[] {inWindow(zoom(1410, 5, 2)), zoom(5, 5, 2), zoom(749, 5, 2).put("coord_space", "screen"),
                inWindow(zoom(5, H, 2))}) outside(p, null);
        // From the last picture: of this window, and of the whole screen.
        Screenshot half = of(inWindow(zoom(200, 600, 2)), null);
        assertEquals("750,136,926,368", shows(of(zoom(0, 0, 4).put("coord_space", "screenshot"), half)));
        Screenshot all = Screenshot.create(W, H, new JSONObject().put("max_width", 1080), null);
        assertEquals("750,0,1455,928", shows(of(zoom(376, 5, 2).put("coord_space", "screenshot"), all)));
        outside(zoom(100, 5, 2).put("coord_space", "screenshot"), all);
        assertEquals("invalid_args", assertThrows(BridgeException.class,
                () -> of(zoom(5, 5, 2).put("screenshot_id", all.id), all)).code);
    }

    @Test public void aWindowIsTheLimitOfItsCrop() throws Exception {
        assertEquals("760,20,860,220", shows(of(new JSONObject().put("crop", inWindow(crop(10, 20, 100, 200))), null)));
        assertEquals("760,20,860,220",
                shows(of(new JSONObject().put("crop", crop(760, 20, 100, 200)), null)));
        for (JSONObject c : new JSONObject[] {crop(740, 0, 100, 100).put("coord_space", "screen"),
                crop(10, 20, 100, 200), inWindow(crop(1400, 0, 20, 20)), inWindow(crop(0, 1800, 20, 100)),
                inWindow(crop(Integer.MAX_VALUE, 0, 1, 1)), crop(Integer.MAX_VALUE, 0, 1, 1),
                crop(2150, 0, 20, 20).put("coord_space", "screen")}) outside(new JSONObject().put("crop", c), null);
        // Rounding along the edge of the window is cut off. A crop beyond it is refused.
        Screenshot all = Screenshot.create(W, H, new JSONObject().put("max_width", 719), null);
        assertEquals("750,0,1052,301", shows(of(new JSONObject().put("crop",
                crop(249, 0, 101, 100).put("coord_space", "screenshot")), all)));
        outside(new JSONObject().put("crop", crop(200, 0, 100, 100).put("coord_space", "screenshot")), all);
    }

    /** An app moved over the edge: its corner is off the screen, and coordinates in it count from there. */
    @Test public void aWindowOverTheEdgeCountsFromItsCorner() throws Exception {
        Rect raw = new Rect(-200, -100, 800, 900);
        Screenshot.ScreenContext screen = new Screenshot.ScreenContext(W, H, 0, null, -1);
        JSONObject crop = new JSONObject().put("crop", inWindow(crop(300, 150, 200, 100)));
        assertEquals("100,50,300,150", shows(Screenshot.create(screen, crop, null, raw)));
        assertEquals("the caller's window is left alone", new Rect(-200, -100, 800, 900), raw);
        assertEquals("0,0,800,900", shows(Screenshot.create(screen, new JSONObject(), null, raw)));
        assertEquals("200,175,600,625", shows(Screenshot.create(screen, inWindow(zoom(600, 500, 2)), null, raw)));
        for (JSONObject p : new JSONObject[] {new JSONObject().put("crop", inWindow(crop(150, 150, 200, 100))), inWindow(zoom(150, 500, 2))}) {
            assertEquals(p.toString(), "out_of_bounds",
                    assertThrows(BridgeException.class, () -> Screenshot.create(screen, p, null, raw)).code);
        }
    }

    /** A refusal names the part that can be shown, in the coordinates of the request. */
    @Test public void aRefusedCropSaysWhatThereIs() throws Exception {
        Rect over = new Rect(-200, 400, 800, 1500);
        Screenshot.ScreenContext screen = new Screenshot.ScreenContext(1856, 2160, 0, null, -1);
        JSONObject inWindow = new JSONObject().put("crop", inWindow(crop(150, 300, 200, 200)));
        assertEquals("crop is outside the part of the window on the screen (x 200 to 1000, y 0 to 1100).",
                assertThrows(BridgeException.class, () -> Screenshot.create(screen, inWindow, null, over)).getMessage());
        JSONObject onScreen = new JSONObject().put("crop", crop(700, 300, 200, 200).put("coord_space", "screen"));
        assertEquals("crop is outside the part of the window on the screen (x 0 to 800, y 400 to 1500 in screen pixels).",
                assertThrows(BridgeException.class, () -> Screenshot.create(screen, onScreen, null, over)).getMessage());
        assertEquals("center is outside the part of the window on the screen (x 200 to 1000, y 0 to 1100).",
                assertThrows(BridgeException.class, () -> Screenshot.create(screen, inWindow(zoom(100, 300, 2)), null, over)).getMessage());
        assertEquals("crop is outside the 1000x1100 window.", assertThrows(BridgeException.class,
                () -> Screenshot.create(screen, new JSONObject().put("crop", inWindow(crop(900, 0, 200, 200))), null,
                        new Rect(400, 400, 1400, 1500))).getMessage());
    }

    @Test public void zoomMapsNestedRegionsAndLastPixel() throws Exception {
        Screenshot full = Screenshot.create(1080, 2400, new JSONObject().put("max_width", 540), null);
        JSONObject args = new JSONObject().put("grid_step", 10).put("max_width", 600)
                .put("crop", crop(440, 1100, 100, 100).put("coord_space", "screenshot"));
        Screenshot zoom = Screenshot.create(1080, 2400, args, full);
        assertEquals(10, zoom.step);
        assertEquals(600, zoom.width);
        assertEquals(600, zoom.height);
        assertArrayEquals(new int[] {880, 2200}, zoom.map(0, 0));
        assertArrayEquals(new int[] {980, 2300}, zoom.map(300, 300));
        assertArrayEquals(new int[] {1079, 2399}, zoom.map(599, 599));
        assertEquals("out_of_bounds", assertThrows(BridgeException.class, () -> zoom.map(600, 0)).code);
        args.put("crop", crop(2, 2, 2, 2).put("coord_space", "screenshot"));
        Screenshot nested = Screenshot.create(1080, 2400, args, zoom);
        assertArrayEquals(new int[] {880, 2200}, nested.map(0, 0));
        assertArrayEquals(new int[] {881, 2201}, nested.map(599, 599));
        args.put("crop", crop(250, 235, 10, 20));
        Screenshot absolute = Screenshot.create(1080, 2400, args, nested);
        assertArrayEquals(new int[] {255, 245}, absolute.map(300, 600));
        assertEquals(1200, absolute.height);
        assertEquals(0, Screenshot.create(1080, 2400, new JSONObject(), absolute).step);
    }

    @Test public void boundsAndClientOwnership() throws Exception {
        JSONObject options = new JSONObject().put("crop", crop(1079, 0, 1, 2400)).put("max_width", 1080);
        Screenshot narrow = Screenshot.create(1080, 2400, options, null);
        assertEquals(2400, narrow.height);
        assertEquals(1, narrow.width);
        assertArrayEquals(new int[] {1079, 2399}, narrow.map(0, 2399));
        options.put("crop", crop(0, 0, 1, 1).put("coord_space", "screenshot"));
        assertEquals("no_screenshot", assertThrows(BridgeException.class,
                () -> Screenshot.create(1080, 2400, options, null)).code);
        assertEquals("stale_screenshot", assertThrows(BridgeException.class,
                () -> Screenshot.create(2400, 1080, options, narrow)).code);
        options.put(RpcDispatcher.PARAM_CALLER_ID, "other");
        assertEquals("no_screenshot", assertThrows(BridgeException.class,
                () -> Screenshot.create(1080, 2400, options, narrow)).code);
    }

    @Test public void olderImageIsRejectedEvenWhenTheCoordinatesStillFit() throws Exception {
        JSONObject args = new JSONObject().put(RpcDispatcher.PARAM_CALLER_ID, "owner");
        Screenshot full = Screenshot.create(1080, 2400, args, null);
        JSONObject rect = crop(140, 660, 140, 140).put("coord_space", "screenshot")
                .put("screenshot_id", full.id);
        Screenshot zoom = Screenshot.create(1080, 2400, args.put("crop", rect), full);
        assertNotEquals(full.id, zoom.id);
        assertEquals(full.width, zoom.width);
        assertEquals("stale_screenshot", assertThrows(BridgeException.class,
                () -> Screenshot.create(1080, 2400, args, zoom)).code);
        JSONObject point = new JSONObject().put("x", 450).put("y", 170)
                .put(RpcDispatcher.PARAM_CALLER_ID, "owner").put("screenshot_id", full.id);
        assertEquals("invalid_args", assertThrows(BridgeException.class,
                () -> Screenshot.forCoordinates(zoom, point, point, 1080, 2400)).code);
        point.put("coord_space", "screenshot");
        assertEquals("stale_screenshot", assertThrows(BridgeException.class,
                () -> Screenshot.forCoordinates(zoom, point, point, 1080, 2400)).code);
        point.put("screenshot_id", zoom.id);
        assertSame(zoom, Screenshot.forCoordinates(zoom, point, point, 1080, 2400));
        point.put(RpcDispatcher.PARAM_CALLER_ID, "other");
        assertEquals("no_screenshot", assertThrows(BridgeException.class,
                () -> Screenshot.forCoordinates(zoom, point, point, 1080, 2400)).code);
    }

    @Test public void swipeAndClickRejectMissingOrInvalidImageReferences() throws Exception {
        TestApp.reset();
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, "com.x8bit.bitwarden").commit();
        A11y.reset();
        A11y a = new A11y();
        PhoneAccessibilityService.instance = a.service;
        a.app("Canvas", Node.of("example.canvas", "View", 0, 0, 320, 470));
        RpcDispatcher rpc = new RpcDispatcher(a.service);
        JSONObject args = new JSONObject().put("coord_space", "screenshot").put("return_tree", false);
        JSONObject swipe = new JSONObject(args.toString()).put("x1", 5).put("y1", 6).put("x2", 50).put("y2", 60);
        JSONObject click = new JSONObject(args.toString()).put("x", 5).put("y", 6);
        for (String action : new String[]{"click", "scroll"}) {
            JSONObject request = action.equals("click") ? click : swipe;
            for (String space : new String[]{"screenshot", "typo", "screen"}) {
                request.put("coord_space", space).put("screenshot_id", "missing");
                JSONObject out = rpc.dispatch(action, request, SystemClock.uptimeMillis() + 5000, "test", 0);
                assertEquals(out.toString(), "not_sent", out.optString("outcome"));
                assertEquals("screenshot".equals(space) ? "no_screenshot" : "invalid_args", out.getString("error_code"));
            }
        }
        assertTrue(org.robolectric.Shadows.shadowOf(a.service).getGesturesDispatched().isEmpty());
    }

    @Test public void onlyOmissionUsesDefaults() throws Exception {
        JSONObject options = new JSONObject();
        for (String key : new String[] {"grid", "crop", "grid_step", "quality", "max_width"}) {
            assertEquals("invalid_args", assertThrows(BridgeException.class,
                    () -> Screenshot.create(1080, 2400, new JSONObject().put(key, JSONObject.NULL), null)).code);
        }
        Screenshot plain = Screenshot.create(1080, 2400, options, null);
        assertEquals(0, plain.step);
        assertEquals(720, plain.width);
        assertEquals(1600, plain.height);
        assertEquals(20, Screenshot.create(1080, 2400, options.put("grid_step", 20), null).step);
    }

    @Test public void rejectsMalformedRequestsBeforeCapture() throws Exception {
        for (JSONObject bad : new JSONObject[] {
                new JSONObject().put("grid_step", 9), new JSONObject().put("grid_step", 201),
                new JSONObject().put("grid_step", 10.5), new JSONObject().put("grid_step", "20"),
                new JSONObject().put("grid_step", 20).put("grid", false),
                new JSONObject().put("crop", "bad"), new JSONObject().put("crop", new JSONObject()),
                new JSONObject().put("crop", crop(-1, 0, 1, 1)),
                new JSONObject().put("crop", crop(0, 0, 0, 1)),
                new JSONObject().put("crop", crop(900, 0, Integer.MAX_VALUE, 55)),
                new JSONObject().put("crop", crop(0, 2399, 10, 2)),
                new JSONObject().put("crop", crop(0, 0, 1, 1).put("coord_space", "bogus"))}) {
            assertEquals("invalid_args", assertThrows(BridgeException.class,
                    () -> Screenshot.create(1080, 2400, bad, null)).code);
        }
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    public void croppedJpegContainsOnlyTheRegionAndLabelsUseImagePixels() throws Exception {
        Bitmap source = Bitmap.createBitmap(320, 480, Bitmap.Config.ARGB_8888);
        source.eraseColor(Color.RED);
        android.graphics.Paint paint = new android.graphics.Paint();
        paint.setColor(Color.BLUE);
        new android.graphics.Canvas(source).drawRect(120, 300, 200, 340, paint);
        JSONObject args = new JSONObject().put("crop", crop(120, 300, 80, 40)).put("max_width", 480);
        for (int step : new int[] {0, 10, 20, 50, 100}) {
            if (step > 0) args.put("grid_step", step);
            Screenshot zoom = Screenshot.create(320, 480, args, null);
            JSONObject result = zoom.encode(source, 95).result;
            assertEquals(zoom.id, result.getString("screenshot_id"));
            assertEquals(120, result.getJSONObject("crop").getInt("x"));
            assertEquals("screen", result.getJSONObject("crop").getString("coord_space"));
            assertEquals(step, result.optInt("grid_step", 0));
            byte[] data = Base64.decode(result.getString("base64"), Base64.DEFAULT);
            Bitmap image = BitmapFactory.decodeByteArray(data, 0, data.length);
            assertEquals(480, image.getWidth());
            assertEquals(240, image.getHeight());
            assertTrue(Color.blue(image.getPixel(235, 115)) > 200);
            if (step > 0) assertTrue(Color.red(image.getPixel(step, 115)) > 40);
            assertEquals(Color.BLUE, source.getPixel(125, 310));
            image.recycle();
        }
        source.recycle();
    }

    @Test public void gridCannotBypassScreenGuards() throws Exception {
        TestApp.reset();
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, "com.x8bit.bitwarden").commit();
        A11y.reset();
        A11y a = new A11y();
        PhoneAccessibilityService.instance = a.service;
        for (String pkg : new String[] {BridgeService.PACKAGE, "com.x8bit.bitwarden"}) {
            a.clear().app("Protected", Node.of(pkg, "View", 0, 0, 320, 400));
            JSONObject result = new RpcDispatcher(a.service).dispatch("screenshot", new JSONObject().put("grid_step", 10)
                    .put("crop", crop(15, 30, 40, 40)), SystemClock.uptimeMillis() + 5000, "test", 0);
            assertEquals(pkg.equals(BridgeService.PACKAGE) ? "protected_ui" : "blocked_app", result.getString("error_code"));
            assertFalse(result.has("base64"));
        }
    }

    private static JSONObject zoom(int x, int y, double factor) throws Exception {
        return new JSONObject().put("center_x", x).put("center_y", y).put("zoom", factor);
    }

    @Test public void zoomCenterTracksLastJpegAndClampsInsideTheSource() throws Exception {
        Screenshot full = Screenshot.create(1080, 2400, new JSONObject().put("max_width", 540), null);
        JSONObject opts = zoom(270, 600, 2).put("coord_space", "screenshot")
                .put("screenshot_id", full.id).put("grid_step", 25).put("max_width", 540);
        Screenshot middle = Screenshot.create(1080, 2400, opts, full);
        assertEquals(25, middle.step);
        assertArrayEquals(new int[]{270, 600}, middle.map(0, 0));
        assertArrayEquals(new int[]{540, 1200}, middle.map(270, 600));
        assertArrayEquals(new int[]{809, 1799}, middle.map(539, 1199));

        opts.put("center_x", 539).put("center_y", 1199);
        assertEquals("stale_screenshot", assertThrows(BridgeException.class,
                () -> Screenshot.create(1080, 2400, opts, middle)).code);
        opts.put("screenshot_id", middle.id);
        Screenshot edge = Screenshot.create(1080, 2400, opts, middle);
        assertArrayEquals(new int[]{540, 1200}, edge.map(0, 0));
        assertArrayEquals(new int[]{809, 1799}, edge.map(539, 1199));
        opts.put(RpcDispatcher.PARAM_CALLER_ID, "other");
        assertEquals("no_screenshot", assertThrows(BridgeException.class,
                () -> Screenshot.create(1080, 2400, opts, middle)).code);
        Screenshot absolute = Screenshot.create(1080, 2400, zoom(0, 0, 2.5).put("max_width", 540), edge);
        assertArrayEquals(new int[]{0, 0}, absolute.map(0, 0));
        assertArrayEquals(new int[]{431, 959}, absolute.map(539, 1199));
    }

    @Test public void contextChangesInvalidateScreenshotCoordinates() throws Exception {
        Screenshot.ScreenContext initial = new Screenshot.ScreenContext(1080, 2400, 0, "com.app.one", 10);
        JSONObject meta = new JSONObject().put(RpcDispatcher.PARAM_CALLER_ID, "c1");
        Screenshot shot = Screenshot.create(initial, meta, null);

        JSONObject coords = new JSONObject()
                .put(RpcDispatcher.PARAM_CALLER_ID, "c1")
                .put("coord_space", "screenshot")
                .put("screenshot_id", shot.id);
        // Same context passes.
        assertSame(shot, Screenshot.forCoordinates(shot, coords, coords, initial));
        // 180-degree rotation keeps width/height identical but invalidates coordinates.
        Screenshot.ScreenContext flipped180 = new Screenshot.ScreenContext(1080, 2400, 2, "com.app.one", 10);
        assertEquals("stale_screenshot", assertThrows(BridgeException.class,
                () -> Screenshot.forCoordinates(shot, coords, coords, flipped180)).code);
        // Foreground app switch invalidates coordinates.
        Screenshot.ScreenContext otherApp = new Screenshot.ScreenContext(1080, 2400, 0, "com.app.two", 10);
        assertEquals("stale_screenshot", assertThrows(BridgeException.class,
                () -> Screenshot.forCoordinates(shot, coords, coords, otherApp)).code);
        // Active window switch (dialog / popup) invalidates coordinates.
        Screenshot.ScreenContext otherWindow = new Screenshot.ScreenContext(1080, 2400, 0, "com.app.one", 11);
        assertEquals("stale_screenshot", assertThrows(BridgeException.class,
                () -> Screenshot.forCoordinates(shot, coords, coords, otherWindow)).code);
    }

    @Test public void encodeIncludesRotationAndPackage() throws Exception {
        Bitmap source = Bitmap.createBitmap(320, 480, Bitmap.Config.ARGB_8888);
        Screenshot.ScreenContext ctx = new Screenshot.ScreenContext(320, 480, 1, "example.canvas", 7);
        Screenshot shot = Screenshot.create(ctx, new JSONObject(), null);
        JSONObject out = shot.encode(source, 75).result;
        assertEquals(90, out.getInt("rotation"));
        assertEquals("example.canvas", out.getString("package"));
        source.recycle();
    }

    @Test public void zoomHandlesOnePixelAndRejectsIncompleteOrConflictingArguments() throws Exception {
        Screenshot one = Screenshot.create(1080, 2400, new JSONObject().put("crop", crop(9, 52, 1, 1)), null);
        Screenshot again = Screenshot.create(1080, 2400, zoom(1, 1, 16).put("coord_space", "screenshot"), one);
        assertArrayEquals(new int[]{9, 52}, again.map(0, 0));
        for (JSONObject bad : new JSONObject[]{
                zoom(20, 10, 0.99), zoom(20, 10, 17), zoom(-1, 10, 2), zoom(1080, 10, 2),
                zoom(0, 2400, 2), zoom(5, 5, 2).put("center_y", 1.5), zoom(5, 5, 2).put("zoom", "2"),
                zoom(5, 5, 2).put("crop", crop(0, 0, 10, 10)), new JSONObject().put("zoom", 2),
                new JSONObject().put("center_x", 5).put("center_y", 5)}) {
            assertEquals("invalid_args", assertThrows(BridgeException.class,
                    () -> Screenshot.create(1080, 2400, bad, null)).code);
        }
    }
}
