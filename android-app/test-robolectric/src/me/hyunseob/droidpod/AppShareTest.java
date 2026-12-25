package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.app.KeyguardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Base64;
import android.view.accessibility.AccessibilityWindowInfo;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowSystemClock;

/** phone_share: what another app is handed, by whom, and what is refused before anything is opened (AppShare). */
@RunWith(RobolectricTestRunner.class)
public class AppShareTest {
    private static final String CHAT = "com.example.chat";
    private static final String CLOCK = "com.example.clock";
    private static final String BANK = "com.x8bit.bitwarden";
    private static final byte[] PNG = java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=");
    private static final byte[] PDF = "%PDF-1.7\n1 0 obj<<>>endobj\n%%EOF\n".getBytes(StandardCharsets.UTF_8);
    /** Answers at once: what comes up is not what these tests are about. */
    private static final String QUICK = ",\"timeout_ms\":0,\"return_tree\":false}";

    private Application app;
    private A11y a;
    private RpcDispatcher rpc;
    private FakeGallery gallery;
    private FakeGallery downloads;

    @Before
    public void setup() throws Exception {
        TestApp.reset();
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, BANK).commit();
        A11y.reset();
        a = new A11y();
        show("com.example.home");
        PhoneAccessibilityService.instance = a.service;
        app = TestApp.app();
        rpc = new RpcDispatcher(app);
        gallery = FakeGallery.install();
        gallery.storedDisplayName = "cover.png";
        downloads = new FakeGallery();
        downloads.storedDisplayName = "report.pdf";
        GallerySave.setDownloadsStoreForTest(downloads);
        installed(CHAT, "image/*", "text/plain", "application/pdf");
        installed(BANK, "text/plain");
        installed(CLOCK);
        installed(BridgeService.PACKAGE, "text/plain");
        while (started() != null) { }
    }

    @After
    public void tearDown() {
        GallerySave.setStoreForTest(null);
        GallerySave.setDownloadsStoreForTest(null);
        PhoneAccessibilityService.instance = null;
    }

    /** An app with an icon that takes these types from Android's share. */
    private void installed(String pkg, String... types) throws Exception {
        ComponentName main = new ComponentName(pkg, pkg + ".Main");
        ActivityInfo info = shadowOf(app.getPackageManager()).addActivityIfNotPresent(main);
        info.exported = true;
        shadowOf(app.getPackageManager()).addOrUpdateActivity(info);
        IntentFilter icon = new IntentFilter(Intent.ACTION_MAIN);
        icon.addCategory(Intent.CATEGORY_LAUNCHER);
        shadowOf(app.getPackageManager()).addIntentFilterForActivity(main, icon);
        for (String type : types) {
            IntentFilter send = new IntentFilter(Intent.ACTION_SEND, type);
            send.addCategory(Intent.CATEGORY_DEFAULT);
            shadowOf(app.getPackageManager()).addIntentFilterForActivity(main, send);
        }
    }

    /** An app with this name. */
    private void named(String pkg, String name) {
        PackageInfo p = new PackageInfo();
        p.packageName = pkg;
        p.applicationInfo = new ApplicationInfo();
        p.applicationInfo.packageName = pkg;
        p.applicationInfo.nonLocalizedLabel = name;
        shadowOf(app.getPackageManager()).installPackage(p);
    }

    /** An entry in the Share menu, which has no icon on the home screen. Returns its activity. */
    private String place(String pkg, String activity, String label, String... types) throws Exception {
        ComponentName name = new ComponentName(pkg, pkg + activity);
        ActivityInfo info = shadowOf(app.getPackageManager()).addActivityIfNotPresent(name);
        info.exported = true;
        info.nonLocalizedLabel = label;
        shadowOf(app.getPackageManager()).addOrUpdateActivity(info);
        for (String type : types) {
            IntentFilter send = new IntentFilter(Intent.ACTION_SEND, type);
            send.addCategory(Intent.CATEGORY_DEFAULT);
            shadowOf(app.getPackageManager()).addIntentFilterForActivity(name, send);
        }
        return name.getClassName();
    }

    private void icon(String pkg, String label) throws Exception {
        ComponentName name = new ComponentName(pkg, pkg + ".Icon");
        ActivityInfo info = shadowOf(app.getPackageManager()).addActivityIfNotPresent(name);
        info.nonLocalizedLabel = label;
        shadowOf(app.getPackageManager()).addOrUpdateActivity(info);
        IntentFilter main = new IntentFilter(Intent.ACTION_MAIN);
        main.addCategory(Intent.CATEGORY_LAUNCHER);
        shadowOf(app.getPackageManager()).addIntentFilterForActivity(name, main);
    }

    private JSONObject textTo(String name) throws Exception {
        return call("c1", "share", new JSONObject().put("app", name).put("text", "Hi")
                .put("timeout_ms", 0).put("return_tree", false).toString());
    }

    /** The text went to this app, and to this one activity of it or to whichever Android asks for. */
    private void assertWent(String pkg, String activity, JSONObject r) {
        assertEquals(r.toString(), BridgeException.SENT, r.optString("outcome"));
        assertEquals(r.toString(), pkg, r.optString("package"));
        Intent sent = started();
        assertEquals(pkg, sent.getPackage());
        assertEquals(activity, sent.getComponent() == null ? null : sent.getComponent().getClassName());
    }

    private static String candidates(JSONObject r) {
        return String.valueOf(r.optJSONArray("candidates"));
    }

    private void show(String pkg) {
        a.clear().app(pkg, Node.of(pkg, "View", 0, 0, 320, 470));
    }

    private Intent started() {
        return shadowOf(app).getNextStartedActivity();
    }

    private JSONObject call(String client, String action, String params) throws Exception {
        JSONObject p = new JSONObject(params).put(RpcDispatcher.PARAM_CALLER_ID, client);
        return rpc.dispatch(action, p, SystemClock.uptimeMillis() + 15_000, "test", 0);
    }

    private JSONObject share(String what) throws Exception {
        return call("c1", "share", "{\"app\":\"" + CHAT + "\"," + what + QUICK);
    }

    private static String upload(String client, byte[] data, String name, String mime) throws Exception {
        return FileTransferStore.shared().put(client, data, name, mime, FileRules.sha256Hex(data), 1000L).id;
    }

    private static void assertRefused(String code, JSONObject r) {
        assertEquals(r.toString(), code, r.optString("error_code"));
        assertEquals(r.toString(), BridgeException.NOT_SENT, r.optString("outcome"));
    }

    @Test
    public void handsATextToTheNamedAppAndWaitsForIt() throws Exception {
        FutureTask<JSONObject> task = new FutureTask<>(
                () -> call("c1", "share", "{\"app\":\"" + CHAT + "\",\"text\":\"Hi Ann\"}"));
        new Thread(task).start();
        Intent sent = null;
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!task.isDone() && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle();
            Intent i = started();
            if (i != null) {
                sent = i;
                show(CHAT);
            }
            Thread.sleep(5);
            ShadowSystemClock.advanceBy(Duration.ofMillis(5));
        }
        JSONObject r = task.get(1, TimeUnit.SECONDS);
        assertNotNull("nothing was opened: " + r, sent);
        assertEquals(Intent.ACTION_SEND, sent.getAction());
        assertEquals(CHAT, sent.getPackage());
        assertEquals("text/plain", sent.getType());
        assertEquals("Hi Ann", sent.getStringExtra(Intent.EXTRA_TEXT));
        assertFalse(sent.hasExtra(Intent.EXTRA_STREAM));
        assertEquals("nothing to read", 0, sent.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION);

        assertEquals(r.toString(), BridgeException.SENT, r.getString("outcome"));
        assertTrue(r.toString(), r.getBoolean("launched"));
        assertEquals(CHAT, r.getString("package"));
        assertEquals(CHAT, r.getJSONObject("screen").getString("package"));
        assertFalse("the text belongs to the caller only: " + r, r.toString().contains("Hi Ann"));
    }

    /** Android can leave the shade open over the app that takes it, which then never seems to come. */
    @Test
    @Config(shadows = SlowApps.Service.class)
    public void theShadeIsClosedBeforeSomethingIsShared() throws Exception {
        SlowApps.reset();
        List<String> did = new ArrayList<>();
        SlowApps.onGlobalAction(() -> {
            did.add("dismiss");
            show("com.example.home");
        });
        Rect screen = new Rect(0, 0, 320, 470);
        Node shade = Node.of(PhoneAccessibilityService.SYSTEM_UI, "FrameLayout", 0, 0, 320, 470);
        a.clear();
        shadowOf(a.window(AccessibilityWindowInfo.TYPE_SYSTEM, null, screen, shade)).setActive(true);
        shadowOf(a.service).setRootInActiveWindow(shade.info);

        assertRefused("no_handler", textTo(CLOCK));
        assertRefused("blocked_app", textTo(BANK));
        assertRefused("protected_ui", textTo(BridgeService.PACKAGE));
        assertRefused("file_id_not_found", share("\"file_id\":\"file_gone\""));
        gallery.failInsert = true;
        assertRefused("gallery_failed", share("\"file_id\":\"" + upload("c1", PNG, "cover.png", "image/png") + "\""));
        InputPauseGuard.setPaused(app, true);
        assertRefused("paused", textTo(CHAT));
        InputPauseGuard.setPaused(app, false);
        assertEquals("what is refused changes nothing on the screen", "[]", did.toString());

        FutureTask<JSONObject> task = new FutureTask<>(
                () -> call("c1", "share", "{\"app\":\"" + CHAT + "\",\"text\":\"Hi\"}"));
        new Thread(task).start();
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!task.isDone() && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle();
            if (started() != null) {
                // Under an open shade no app is listed.
                if (did.contains("dismiss")) show(CHAT);
                did.add("start");
            }
            Thread.sleep(5);
            ShadowSystemClock.advanceBy(Duration.ofMillis(5));
        }
        JSONObject r = task.get(1, TimeUnit.SECONDS);
        assertEquals(r.toString(), "[dismiss, start]", did.toString());
        assertTrue(r.toString(), r.getBoolean("launched"));
        assertEquals(r.toString(), CHAT, r.getJSONObject("screen").getString("package"));
    }

    @Test
    public void savesAnUploadOnceAndLetsTheAppReadIt() throws Exception {
        String id = upload("c1", PNG, "cover.png", "image/png");
        for (int i = 0; i < 2; i++) {
            JSONObject r = share("\"file_id\":\"" + id + "\"");
            assertEquals(r.toString(), BridgeException.SENT, r.getString("outcome"));
            assertEquals("cover.png", r.getString("file_name"));
            assertEquals("Pictures/DroidPod/cover.png", r.getString("path"));
            assertEquals("image/png", r.getString("mime_type"));
            assertEquals(PNG.length, r.getInt("size_bytes"));
            assertShared("image/png");
        }
        assertEquals("a second share saved a second copy", 1, gallery.inserts.size());
        assertEquals(PNG.length, gallery.written.size());
    }

    /** Saving it under a better name and sharing it then left two pictures in the gallery. */
    @Test
    public void sharesTheCopyThatWasSavedUnderAnotherName() throws Exception {
        String shot = a.service.images.put("c1", new byte[] {(byte) 0xff, (byte) 0xd8, 1, (byte) 0xff, (byte) 0xd9}, 1000L);
        String[][] files = {
            {upload("c1", PNG, "cover.png", "image/png"), "image/png", "poster.png"},
            {shot, "image/jpeg", "poster.jpg"},
        };
        int saves = 0;
        for (String[] f : files) {
            gallery.storedDisplayName = f[2];
            JSONObject copy = call("c1", "files", "{\"action\":\"copy\",\"source\":\"" + f[0]
                    + "\",\"destination\":\"gallery\",\"filename\":\"" + f[2] + "\",\"operation_id\":\"" + f[2] + "\"}");
            assertEquals(copy.toString(), BridgeException.SENT, copy.getString("outcome"));
            JSONObject r = share("\"file_id\":\"" + f[0] + "\"");
            assertEquals(r.toString(), BridgeException.SENT, r.getString("outcome"));
            assertEquals(r.toString(), "Pictures/DroidPod/" + f[2], r.getString("path"));
            assertShared(f[1]);
            assertEquals("the share saved it again", ++saves, gallery.inserts.size());

            // Once that copy is deleted, the share brings its own again.
            FakeGallery old = gallery;
            gallery = new FakeGallery() {
                @Override public String displayName(Uri uri) {
                    return inserts.isEmpty() ? null : "again";
                }
            };
            GallerySave.setStoreForTest(gallery);
            assertEquals(BridgeException.SENT, share("\"file_id\":\"" + f[0] + "\"").getString("outcome"));
            assertShared(f[1]);
            assertEquals("a deleted copy was handed over", 1, gallery.inserts.size());
            gallery = old;
            GallerySave.setStoreForTest(gallery);
        }
    }

    /** Asked for again, a copy that the owner has deleted is saved once more, and is not answered as saved. */
    @Test
    public void aDeletedCopyIsWrittenAgain() throws Exception {
        String shot = a.service.images.put("c1", new byte[] {(byte) 0xff, (byte) 0xd8, 1, (byte) 0xff, (byte) 0xd9}, 1000L);
        for (String id : new String[] {upload("c1", PNG, "cover.png", "image/png"), shot}) {
            gallery.storedDisplayName = "cover.png";
            int saves = gallery.inserts.size();
            assertFalse(copied(id, "a").getBoolean("replayed"));
            copied(id, "b");
            assertEquals("the file is there", ++saves, gallery.inserts.size());

            gallery.deleted = true;
            assertFalse(copied(id, "c").getBoolean("replayed"));
            assertEquals("answered as saved, and nothing was there", ++saves, gallery.inserts.size());
            assertTrue("what this operation did is still what it did", copied(id, "a").getBoolean("replayed"));
            gallery.deleted = true;
            assertTrue(copied(id, "c").getBoolean("replayed"));
            assertEquals(saves, gallery.inserts.size());

            assertEquals(BridgeException.SENT, share("\"file_id\":\"" + id + "\"").getString("outcome"));
            assertEquals("a deleted copy was handed over", ++saves, gallery.inserts.size());

            gallery.storedDisplayName = null; // the phone cannot tell
            copied(id, "d");
            assertEquals("a second copy beside the first", saves, gallery.inserts.size());
        }
    }

    private JSONObject copied(String id, String operation) throws Exception {
        JSONObject r = call("c1", "files", "{\"action\":\"copy\",\"source\":\"" + id + "\",\"destination\":\"gallery\",\"operation_id\":\""
                + id + operation + "\"}");
        assertEquals(r.toString(), BridgeException.SENT, r.getString("outcome"));
        return r;
    }

    @Test
    public void twoSharesAreNeverTheSameToAndroid() throws Exception {
        share("\"text\":\"first\"");
        Intent first = started();
        share("\"text\":\"second\"");
        Intent second = started();
        assertEquals("second", second.getStringExtra(Intent.EXTRA_TEXT));
        // Android compares them like this, and what looks the same is not handed over again.
        assertFalse("the app would keep showing the first text", second.filterEquals(first));
    }

    private void assertShared(String type) {
        Intent sent = started();
        assertNotNull("nothing was opened", sent);
        assertEquals(CHAT, sent.getPackage());
        assertNull(sent.getComponent());
        assertEquals(type, sent.getType());
        assertEquals(FakeGallery.ENTRY, sent.<Uri>getParcelableExtra(Intent.EXTRA_STREAM));
        assertEquals("Android grants what is in the clip", FakeGallery.ENTRY,
                sent.getClipData().getItemAt(0).getUri());
        assertTrue((sent.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0);
        assertEquals(0, sent.getFlags() & Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
    }

    @Test
    public void sharesAScreenshotAndAFileSavedEarlier() throws Exception {
        String shot = a.service.images.put("c1", new byte[] {(byte) 0xff, (byte) 0xd8, 1, (byte) 0xff, (byte) 0xd9}, 1000L);
        assertEquals(BridgeException.SENT, share("\"file_id\":\"" + shot + "\"").getString("outcome"));
        assertShared("image/jpeg");

        call("c1", "files", "{\"action\":\"write\",\"filename\":\"report.pdf\",\"mime_type\":\"application/pdf\","
                + "\"destination\":\"downloads\",\"operation_id\":\"report-1\",\"data_base64\":\""
                + Base64.encodeToString(PDF, Base64.NO_WRAP) + "\"}");
        JSONObject r = share("\"saved_operation_id\":\"report-1\"");
        assertEquals(r.toString(), "Download/DroidPod/report.pdf", r.getString("path"));
        assertShared("application/pdf");
        assertEquals("it was saved again", 1, downloads.inserts.size());
    }

    @Test
    public void refusesBeforeAnythingIsSavedOrOpened() throws Exception {
        String mine = upload("c1", PNG, "cover.png", "image/png");
        String theirs = upload("c2", PNG, "cover.png", "image/png");
        call("c2", "files", "{\"action\":\"write\",\"filename\":\"report.pdf\",\"mime_type\":\"application/pdf\","
                + "\"destination\":\"downloads\",\"operation_id\":\"theirs\",\"data_base64\":\""
                + Base64.encodeToString(PDF, Base64.NO_WRAP) + "\"}");
        String[][] refused = {
            {BANK, "\"text\":\"Hi\"", "blocked_app"},
            {BridgeService.PACKAGE, "\"text\":\"Hi\"", "protected_ui"},
            {"com.example.missing", "\"text\":\"Hi\"", "app_not_found"},
            {" ", "\"text\":\"Hi\"", "invalid_args"},
            {CLOCK, "\"text\":\"Hi\"", "no_handler"},
            {CLOCK, "\"file_id\":\"" + mine + "\"", "no_handler"},
            {CHAT, "\"file_id\":\"" + theirs + "\"", "file_id_not_found"},
            {CHAT, "\"saved_operation_id\":\"theirs\"", "file_id_not_found"},
            {CHAT, "\"file_id\":\"inbox_abc\"", "invalid_args"},
            {CHAT, "\"file_id\":\"content://media/external/images/media/7\"", "invalid_args"},
            {CHAT, "\"text\":\" \"", "invalid_args"},
            {CHAT, "\"text\":\"Hi\",\"file_id\":\"" + mine + "\"", "invalid_args"},
            {CHAT, "\"text\":\"Hi\",\"uri\":\"content://media/external/images/media/7\"", "invalid_args"},
            {CHAT, "\"text\":\"Hi\",\"component\":\"" + CHAT + "/.Secret\"", "invalid_args"},
            {CHAT, "\"settle\":\"fast\"", "invalid_args"},
        };
        for (String[] c : refused) {
            JSONObject r = call("c1", "share", "{\"app\":\"" + c[0] + "\"," + c[1] + QUICK);
            assertRefused(c[2], r);
        }
        assertNull("something was opened", started());
        assertTrue("something was saved", gallery.inserts.isEmpty());
    }

    /** A refused file says what helps there, and never points at the inbox, whose files cannot be shared. */
    @Test
    public void saysWhatHelpsWhenTheFileIsNotThere() throws Exception {
        JSONObject r = share("\"saved_operation_id\":\"never\"");
        assertRefused("file_id_not_found", r);
        assertTrue(r.toString(), r.getString("hint").contains("operation_id") && r.getString("hint").contains("file_id"));
        r = share("\"file_id\":\"file_neverissued\"");
        assertRefused("file_id_not_found", r);
        assertTrue(r.toString(), r.getString("hint").contains("phone_screenshot") && r.getString("hint").contains("/files"));
        assertFalse(r.toString(), r.toString().contains("inbox"));

        call("c1", "files", "{\"action\":\"write\",\"filename\":\"report.pdf\",\"mime_type\":\"application/pdf\","
                + "\"destination\":\"downloads\",\"operation_id\":\"report-1\",\"data_base64\":\""
                + Base64.encodeToString(PDF, Base64.NO_WRAP) + "\"}");
        GallerySave.setDownloadsStoreForTest(new FakeGallery() {
            @Override public String displayName(Uri uri) {
                return null;
            }
        });
        r = share("\"saved_operation_id\":\"report-1\"");
        assertRefused("file_id_not_found", r);
        assertTrue(r.toString(), r.getString("error").contains("deleted") && r.getString("hint").contains("new operation_id"));
        assertNull("something was opened", started());
    }

    @Test
    public void knowsTheNamesInTheShareMenu() throws Exception {
        named("com.android.bluetooth", "Bluetooth Service");
        place("com.android.bluetooth", ".Send", "Bluetooth", "text/plain");
        assertWent("com.android.bluetooth", null, textTo("Bluetooth"));
        assertWent("com.android.bluetooth", null, textTo("com.android.bluetooth"));

        // One place of an app that has several, and the app itself: then Android asks.
        named("com.example.photos", "Moments");
        icon("com.example.photos", "Moments Camera");
        String feed = place("com.example.photos", ".Feed", "Feed", "text/plain");
        place("com.example.photos", ".Story", "Your story", "text/plain");
        assertWent("com.example.photos", feed, textTo("feed"));
        for (String whole : new String[] {"Moments", "Moments Camera", "moment", "com.example.photos"}) {
            assertWent("com.example.photos", null, textTo(whole));
        }

        // A part of the app's name is no name of the one place that has it in its own.
        named("com.example.chatter", "Chatter");
        String stories = place("com.example.chatter", ".Stories", "Chatter Stories", "text/plain");
        place("com.example.chatter", ".Post", "Post", "text/plain");
        assertWent("com.example.chatter", null, textTo("chatt"));
        assertWent("com.example.chatter", stories, textTo("stories"));

        // Two apps under the same name are never guessed between.
        named("com.example.reader", "Reader");
        place("com.example.reader", ".Send", "Feed", "text/plain");
        JSONObject r = textTo("Feed");
        assertRefused("ambiguous_app", r);
        assertEquals("[{\"name\":\"Moments\",\"package\":\"com.example.photos\"},"
                + "{\"name\":\"Feed\",\"package\":\"com.example.reader\"}]", candidates(r));
        assertNull("something was opened", started());
        // A package is one app only, however much another one's looks like it.
        assertRefused("app_not_found", textTo("com.example.read"));
    }

    @Test
    public void aFullNameIsNotAPartOfAnotherOne() throws Exception {
        named("com.example.notes", "Notes");
        icon("com.example.notes", "Notes");
        named("com.example.keep", "Keep Notes");
        place("com.example.keep", ".Send", "Keep Notes", "text/plain");
        JSONObject r = textTo("Notes");
        assertRefused("no_handler", r);
        assertTrue(r.toString(), candidates(r).contains("com.example.keep"));
        assertRefused("no_handler", textTo("com.example.notes"));
        assertNull("something was opened", started());
        assertWent("com.example.keep", null, textTo("keep"));
    }

    @Test
    public void aRefusalNamesWhoTakesItButNoProtectedAppAndNoDroidPod() throws Exception {
        String other = BridgeService.PACKAGE + ".fold6";
        String vault = "com.example.vault";
        for (String pkg : new String[] {other, vault}) {
            named(pkg, "Secret");
            place(pkg, ".Send", "Secret send", "text/plain");
        }
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, BANK + "," + vault).commit();
        named("com.example.shut", "Shut");
        place("com.example.shut", ".Send", "Shut", "text/plain");
        shadowOf(app.getPackageManager()).addOrUpdateActivity(withPermission("com.example.shut", ".Send"));

        for (boolean guard : new boolean[] {true, false}) {
            Prefs.setSensitiveGuard(app, guard);
            if (!guard) TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, "").commit();
            for (String[] c : new String[][] {{CLOCK, "no_handler"}, {"No such app", "app_not_found"}}) {
                JSONObject r = textTo(c[0]);
                assertRefused(c[1], r);
                String named = candidates(r);
                assertTrue(named, named.contains(CHAT));
                assertFalse(named, named.contains(BridgeService.PACKAGE) || named.contains("com.example.shut"));
                assertEquals(named, !guard, named.contains(BANK));
                assertEquals(named, !guard, named.contains(vault));
            }
        }
        // By its name nothing tells that a protected app without an icon is there.
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, vault).commit();
        Prefs.setSensitiveGuard(app, true);
        JSONObject r = textTo("Secret send");
        assertRefused("app_not_found", r);
        assertFalse(r.toString(), r.toString().contains(vault) || r.toString().contains(other));
        assertRefused("blocked_app", textTo(vault));
        assertRefused("blocked_app", textTo(other));

        // How many there are is said when not all of them are listed.
        r = textTo(CLOCK);
        assertFalse(r.toString(), r.has("candidates_total"));
        int few = r.getJSONArray("candidates").length();
        for (int i = 0; i < 10; i++) place("com.example.more" + i, ".Send", "More " + i, "text/plain");
        r = textTo(CLOCK);
        assertEquals(8, r.getJSONArray("candidates").length());
        assertEquals(r.toString(), few + 10, r.getInt("candidates_total"));
        r = textTo("more");
        assertRefused("ambiguous_app", r);
        assertEquals(8, r.getJSONArray("candidates").length());
        assertEquals(r.toString(), 10, r.getInt("candidates_total"));
        assertNull("something was opened", started());
    }

    @Test
    public void aProtectedAppStillMakesANameUnclear() throws Exception {
        String vault = "com.example.vault";
        named(vault, "Money Vault");
        icon(vault, "Money Vault");
        place(vault, ".Send", "Money Vault", "text/plain");
        named("com.example.money", "Money Notes");
        icon("com.example.money", "Money Notes");
        place("com.example.money", ".Send", "Money Notes", "text/plain");
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, vault).commit();

        JSONObject r = textTo("money");
        assertRefused("ambiguous_app", r);
        assertEquals("[{\"name\":\"Money Notes\",\"package\":\"com.example.money\"}]", candidates(r));
        assertFalse("the protected one is not named: " + r, r.toString().contains("ault"));
        assertNull("something was opened", started());
        assertWent("com.example.money", null, textTo("money notes"));
        assertWent("com.example.money", null, textTo("com.example.money"));
        assertRefused("blocked_app", textTo("money vault"));
    }

    private ActivityInfo withPermission(String pkg, String activity) throws Exception {
        ActivityInfo info = app.getPackageManager().getActivityInfo(new ComponentName(pkg, pkg + activity), 0);
        info.permission = "com.example.permission.SHUT";
        return info;
    }

    @Test
    public void saysHowAFileGetsIntoTheInbox() throws Exception {
        place(BridgeService.PACKAGE, ".ShareReceiverActivity", "DroidPod Inbox", "text/plain");
        for (String name : new String[] {BridgeService.PACKAGE, "DroidPod Inbox", "inbox"}) {
            JSONObject r = textTo(name);
            assertRefused("protected_ui", r);
            assertTrue(r.toString(), r.getString("hint").contains("only the user can confirm it"));
        }
        assertNull("something was opened", started());
        // It is no rival to an app that can be meant.
        named("com.example.box", "Inbox by Example");
        place("com.example.box", ".Send", "Inbox by Example", "text/plain");
        assertWent("com.example.box", null, textTo("inbox"));
    }

    /** A share that would wait for the display or the lock screen, with a clock that moves on. */
    private JSONObject shareInTime(String what) throws Exception {
        FutureTask<JSONObject> task = new FutureTask<>(() -> share(what));
        new Thread(task).start();
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!task.isDone() && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle();
            Thread.sleep(2);
            ShadowSystemClock.advanceBy(Duration.ofMillis(20));
        }
        return task.get(1, TimeUnit.SECONDS);
    }

    @Test
    public void leavesADarkOrLockedScreenAlone() throws Exception {
        String id = upload("c1", PNG, "cover.png", "image/png");
        PowerManager power = app.getSystemService(PowerManager.class);
        KeyguardManager keyguard = app.getSystemService(KeyguardManager.class);
        // The lock screen asks for no PIN: wake would open it, and only wake, open_app and open_url may.
        for (boolean service : new boolean[] {true, false}) {
            PhoneAccessibilityService.instance = service ? a.service : null;
            for (String what : new String[] {"\"text\":\"Hi\"", "\"file_id\":\"" + id + "\""}) {
                shadowOf(keyguard).setKeyguardLocked(true);
                shadowOf(power).setIsInteractive(false);
                assertRefused("screen_off", shareInTime(what));
                assertFalse("the display was turned on", power.isInteractive());
                shadowOf(power).setIsInteractive(true);
                JSONObject r = shareInTime(what);
                assertRefused("device_locked", r);
                assertFalse(r.toString(), r.getBoolean("credential_required"));
                assertTrue("the lock screen was opened", keyguard.isKeyguardLocked());
                assertNull("something was opened", started());
            }
            assertTrue("something was saved", gallery.inserts.isEmpty());
            shadowOf(keyguard).setKeyguardLocked(false);
            assertEquals(BridgeException.SENT, share("\"text\":\"Hi\"").getString("outcome"));
            assertNotNull(started());
        }
    }

    @Test
    public void doesNotHandOverAScreenshotWhileAProtectedAppIsUp() throws Exception {
        String shot = a.service.images.put("c1", new byte[] {(byte) 0xff, (byte) 0xd8, 1, (byte) 0xff, (byte) 0xd9}, 1000L);
        show(BANK);
        assertRefused("file_id_not_found", share("\"file_id\":\"" + shot + "\""));
        assertNull(started());
    }

    @Test
    public void noticesThatTheSavedFileIsGone() throws Exception {
        String id = upload("c1", PNG, "cover.png", "image/png");
        assertEquals(BridgeException.SENT, share("\"file_id\":\"" + id + "\"").getString("outcome"));
        assertNotNull(started());
        gallery.storedDisplayName = null;
        assertRefused("file_id_not_found", share("\"file_id\":\"" + id + "\""));
        assertNull("the app was sent to a file that is not there", started());
    }

    @Test
    public void aPauseStopsItEvenWhileTheFileIsSaved() throws Exception {
        String id = upload("c1", PNG, "cover.png", "image/png");
        gallery = new FakeGallery() {
            @Override
            public OutputStream open(Uri uri) throws IOException {
                InputPauseGuard.setPaused(app, true);
                InputPauseGuard.setPaused(app, false);
                return super.open(uri);
            }
        };
        gallery.storedDisplayName = "cover.png";
        GallerySave.setStoreForTest(gallery);
        assertRefused("paused", share("\"file_id\":\"" + id + "\""));

        InputPauseGuard.setPaused(app, true);
        assertRefused("paused", share("\"text\":\"Hi\""));
        assertNull("opened although paused", started());
    }
}
