package me.hyunseob.droidpod;

import static org.robolectric.Shadows.shadowOf;

import android.graphics.Rect;
import android.text.InputType;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.util.ReflectionHelpers;

/**
 * The screen as a client reads it: which views become lines of the tree, what
 * each line says, what is left out, and when a node id stops being good.
 */
@RunWith(RobolectricTestRunner.class)
public class ScreenTreeTest {
    private static final String SETTINGS = "com.android.settings";
    private static final String CHAT = "com.example.chat";
    private static final String VAULT = "com.x8bit.bitwarden";
    private static final String SYSTEM_UI = "com.android.systemui";

    @Before
    public void freshInstall() {
        TestApp.reset();
        TestApp.prefs().edit().putString(Prefs.KEY_GUARD_APPS, "com.x8bit.bitwarden").commit();
        A11y.reset();
    }

    private static Node view(String pkg, String cls, int l, int t, int r, int b) {
        return Node.of(pkg, "android.widget." + cls, l, t, r, b);
    }

    private static Node settingsScreen() {
        String p = SETTINGS;
        Node list = view(p, "RecyclerView", 0, 64, 320, 470).scroll().id(p + ":id/list");
        list.add(
                view(p, "LinearLayout", 0, 64, 320, 112).click().add(
                        view(p, "TextView", 16, 70, 200, 90).text("Wi-Fi").id("android:id/title"),
                        view(p, "TextView", 16, 90, 200, 108).text("Connected to Home").id("android:id/summary")),
                view(p, "LinearLayout", 0, 112, 320, 160).click().add(
                        view(p, "TextView", 16, 118, 200, 138).text("Bluetooth"),
                        view(p, "TextView", 16, 138, 200, 156).text("Off"),
                        view(p, "Switch", 260, 120, 310, 152).click().check(false).desc("Bluetooth")),
                view(p, "LinearLayout", 0, 160, 320, 208).click().longClick().text("Display").add(
                        view(p, "TextView", 16, 166, 200, 186).text("display"),
                        view(p, "TextView", 16, 186, 200, 204).text("Dark theme"),
                        view(p, "TextView", 210, 186, 300, 204).text("Dark theme")),
                view(p, "LinearLayout", 0, 208, 320, 256).click().disable().add(
                        view(p, "ImageView", 16, 216, 48, 248).desc("Battery icon"),
                        view(p, "TextView", 56, 214, 200, 234).text("Battery")),
                view(p, "LinearLayout", 0, 256, 320, 304).click().add(
                        view(p, "TextView", 0, 256, 40, 270).text("one"),
                        view(p, "TextView", 40, 256, 80, 270).text("two"),
                        view(p, "TextView", 80, 256, 120, 270).text("three"),
                        view(p, "TextView", 120, 256, 160, 270).text("four"),
                        view(p, "TextView", 160, 256, 200, 270).text("five"),
                        view(p, "TextView", 200, 256, 240, 270).text("six"),
                        view(p, "TextView", 240, 256, 280, 270).text("seven")),
                view(p, "FrameLayout", 0, 304, 320, 352).click().add(
                        view(p, "Button", 16, 310, 120, 346).click().text("Advanced")),
                view(p, "FrameLayout", 0, 352, 320, 400).click().id(p + ":id/footer").add(
                        view(p, "Button", 16, 358, 120, 394).click().text("Reset")),
                view(p, "View", 0, 400, 320, 404).click().desc("peeking out from under the bar"),
                view(p, "TextView", 16, 410, 200, 430).text("About phone").select(),
                view(p, "TextView", 16, 430, 200, 450).text("Not on screen").invisible(),
                view(p, "View", 16, 450, 200, 466));
        return view(p, "FrameLayout", 0, 0, 320, 470).add(
                view(p, "TextView", 16, 24, 200, 56).text("  Settings ").id(p + ":id/action_bar_title"),
                view(p, "ImageButton", 272, 24, 304, 56).click().desc("Search settings"),
                list);
    }

    @Test
    public void rowsAndLabels() throws Exception {
        Transcript log = new Transcript();
        A11y a = new A11y();
        a.app("Settings", settingsScreen());
        log.title("a settings screen, as a client asks for it by default");
        log.text(a.capture("{}"));
        log.title("the same with every view that has a size");
        log.text(a.capture("{\"only_interactive\":false}"));
        log.title("the same as JSON");
        log.text(a.capture("{\"format\":\"json\"}"));
        log.title("any other format is the compact one");
        log.text(a.captureSummary("{\"format\":\"xml\"}"));
        Golden.check("tree-rows", log.text());

        // Every JSON node always includes enabled as a boolean (true or false),
        // preserves folded row labels, and includes checked only on checkable nodes.
        JSONObject jsonScreen = a.service.captureScreen(new JSONObject("{\"format\":\"json\"}"));
        org.json.JSONArray nodes = jsonScreen.getJSONArray("nodes");
        boolean sawEnabledTrue = false, sawEnabledFalse = false, sawFoldedWifi = false, sawSwitchChecked = false;
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.getJSONObject(i);
            org.junit.Assert.assertTrue("every json node carries enabled: " + n, n.has("enabled"));
            org.junit.Assert.assertTrue("enabled must be boolean: " + n, n.get("enabled") instanceof Boolean);
            if (n.getBoolean("enabled")) sawEnabledTrue = true;
            else sawEnabledFalse = true;
            if ("Wi-Fi | Connected to Home".equals(n.optString("text"))) sawFoldedWifi = true;
            if ("Switch".equals(n.optString("class"))) {
                org.junit.Assert.assertTrue("checkable switch carries checked", n.has("checked"));
                org.junit.Assert.assertFalse(n.getBoolean("checked"));
                sawSwitchChecked = true;
            } else {
                org.junit.Assert.assertFalse("non-checkable node omits checked: " + n, n.has("checked"));
            }
        }
        org.junit.Assert.assertTrue(sawEnabledTrue && sawEnabledFalse && sawFoldedWifi && sawSwitchChecked);
    }

    @Test
    public void fields() throws Exception {
        String p = CHAT;
        String longText = "0123456789".repeat(31);
        Node root = view(p, "FrameLayout", 0, 0, 320, 470).add(
                view(p, "EditText", 0, 0, 320, 40).edit().click().text("Search").hint("Search").showingHint(),
                view(p, "EditText", 0, 40, 320, 80).edit().text("Name").hint("Name"),
                view(p, "EditText", 0, 80, 320, 120).edit().text("Alice").hint("Name").focus(),
                view(p, "EditText", 0, 120, 320, 160).edit().hint("Email"),
                view(p, "EditText", 0, 160, 320, 200).edit().text("Shown as a hint, no hint text set").showingHint(),
                view(p, "TextView", 0, 200, 320, 220).text("Label").hint("Label"),
                view(p, "EditText", 0, 220, 320, 240).edit().password().text("hunter2").id(p + ":id/password"),
                view(p, "EditText", 0, 240, 320, 260).edit().password().hint("Password"),
                view(p, "EditText", 0, 260, 320, 280).edit().text("hunter2")
                        .inputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD),
                view(p, "EditText", 0, 280, 320, 300).edit().text("hunter2")
                        .inputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD),
                view(p, "EditText", 0, 300, 320, 320).edit().text("hunter2")
                        .inputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD),
                view(p, "EditText", 0, 320, 320, 340).edit().text("1234")
                        .inputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD),
                view(p, "EditText", 0, 340, 320, 360).edit().text("1234")
                        .inputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_NORMAL),
                view(p, "EditText", 0, 360, 320, 380).edit().text("alice@example.com")
                        .inputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS),
                view(p, "TextView", 0, 380, 320, 400).text("two\nlines\r\nhere"),
                view(p, "TextView", 0, 400, 320, 410).text(longText).desc(longText).hint(longText),
                view(p, "Button", 0, 410, 160, 430).click().text("Send").desc("Send"),
                view(p, "Button", 160, 410, 320, 430).click().text("Send").desc("Send the message"),
                view(p, "CheckBox", 0, 430, 160, 450).click().check(true).text("Remember me"),
                Node.of(p, null, 160, 430, 320, 450).click().id("no_package_prefix"),
                Node.of(p, "Button", 0, 450, 160, 470).click().id(p + ":id/"));
        Transcript log = new Transcript();
        A11y a = new A11y();
        a.app("Chat", root);
        log.title("fields, hints and passwords");
        log.text(a.capture("{}"));
        log.title("the same as JSON");
        log.text(a.capture("{\"format\":\"json\"}"));
        Golden.check("tree-fields", log.text());
    }

    private static Node role(Node n, String chrome) {
        n.info.getExtras().putCharSequence("AccessibilityNodeInfo.chromeRole", chrome);
        return n;
    }

    /** Which field a text is in is told by its hint, as long as nothing else says so and nothing secret gets out. */
    @Test
    public void aFilledFieldKeepsItsHint() throws Exception {
        String p = CHAT;
        A11y a = new A11y();
        a.app("Address", view(p, "FrameLayout", 0, 0, 320, 470).add(
                view(p, "EditText", 0, 0, 320, 40).edit().text("411 38").hint("Postcode"),
                view(p, "EditText", 0, 40, 320, 80).edit().text("Town").hint("Town"),
                view(p, "EditText", 0, 80, 320, 120).edit().text("Main St 1").hint("Street").desc("Street"),
                view(p, "EditText", 0, 120, 320, 160).edit().password().text("hunter2").hint("Password").desc("Password"),
                view(p, "EditText", 0, 160, 320, 200).edit().password().text("hunter2").hint("PIN"),
                view(p, "TextView", 0, 200, 320, 240).text("Total").hint("Not a field")));
        String tree = a.capture("{}");
        for (String line : new String[] {"EditText \"411 38\" hint=\"Postcode\" edit", "EditText hint=\"Town\" edit",
                "EditText \"Main St 1\" desc=\"Street\" edit", "EditText desc=\"Password\" hint=\"Password\" edit password(filled)",
                "EditText hint=\"PIN\" edit password(filled)", "TextView \"Total\" ["}) {
            org.junit.Assert.assertTrue(line + " in " + tree, tree.contains(line));
        }
        String json = a.capture("{\"format\":\"json\"}");
        org.junit.Assert.assertTrue(json, json.contains("\"text\":\"411 38\",\"hint\":\"Postcode\""));
        org.junit.Assert.assertFalse(tree + json, (tree + json).contains("hunter2"));
        // The selector finds it under the name the tree shows.
        JSONObject found = a.service.find(new JSONObject("{\"hint\":\"Postcode\"}"));
        org.junit.Assert.assertEquals(found.toString(), 1, found.getInt("count"));
        org.junit.Assert.assertEquals("411 38", found.getJSONArray("matches").getJSONObject(0).getString("text"));

        // So does a drop-down of a web page: its text is what is chosen in it. What else is open or closed gets no longer line.
        a.clear().app("Trip", view(p, "FrameLayout", 0, 0, 320, 470).add(
                role(view(p, "View", 0, 0, 320, 40).click().text("2").hint("Adults"), "comboBoxSelect"),
                role(view(p, "View", 0, 40, 320, 80).click().text("2").hint("Children"), "comboBoxSelect"),
                role(view(p, "View", 0, 80, 320, 120).click().text("Korea").hint("Korea"), "comboBoxSelect"),
                role(view(p, "Button", 0, 120, 320, 160).click().text("Menu").hint("What it opens, at length"), "button")));
        tree = a.capture("{}");
        for (String line : new String[] {"View \"2\" hint=\"Adults\" click", "View \"2\" hint=\"Children\" click", "View \"Korea\" click", "Button \"Menu\" click"}) {
            org.junit.Assert.assertTrue(line + " in " + tree, tree.contains(line));
        }
        json = a.capture("{\"format\":\"json\"}");
        org.junit.Assert.assertTrue(json, json.contains("\"text\":\"2\",\"hint\":\"Children\""));
        found = a.service.find(new JSONObject("{\"hint\":\"Children\"}"));
        org.junit.Assert.assertEquals(found.toString(), "Children", found.getJSONArray("matches").getJSONObject(0).getString("hint"));

        // A hint that carries protected text hides the field, filled or not.
        Set<String> hidden = new HashSet<>();
        GuardText.add(hidden, "Your code is 493817");
        ReflectionHelpers.setStaticField(NotificationBridgeService.class, "protectedTexts", GuardText.freeze(hidden));
        a.clear().app("Shade", view(SYSTEM_UI, "FrameLayout", 0, 0, 320, 470).add(
                view(SYSTEM_UI, "EditText", 0, 0, 320, 40).edit().text("On my way").hint("Your code is 493817"),
                view(SYSTEM_UI, "EditText", 0, 40, 320, 80).edit().text("Hello").hint("Reply")));
        String shade = a.capture("{}") + a.capture("{\"format\":\"json\"}")
                + a.service.find(new JSONObject("{\"editable\":true}"));
        org.junit.Assert.assertTrue(shade, shade.contains("\"Hello\" hint=\"Reply\""));
        org.junit.Assert.assertFalse(shade, shade.contains("493817"));
        ReflectionHelpers.setStaticField(NotificationBridgeService.class, "protectedTexts", GuardText.freeze(new HashSet<>()));

        // Nor does DroidPod's own page tell one of its secrets that way.
        String own = BridgeService.PACKAGE;
        Prefs.saveWebhook(TestApp.app(), "https://hooks.example.com/droidpod?token=t0k3n", "s3cr3t-s3cr3t", "");
        a.clear().app("DroidPod", view(own, "FrameLayout", 0, 0, 320, 470).add(
                view(own, "EditText", 0, 0, 320, 40).edit().text("Name").hint("s3cr3t-s3cr3t")));
        String page = a.capture("{}") + a.capture("{\"format\":\"json\"}")
                + a.service.find(new JSONObject("{\"editable\":true}"));
        org.junit.Assert.assertTrue(page, page.contains("Name"));
        org.junit.Assert.assertFalse(page, page.contains("s3cr3t-s3cr3t"));
    }

    @Test
    public void controlsTellStateValueAndError() throws Exception {
        String p = CHAT;
        Node root = view(p, "FrameLayout", 0, 0, 320, 470).add(
                view(p, "SeekBar", 0, 0, 320, 20).desc("Speed").state("25%").range(0, 200, 50),
                view(p, "ProgressBar", 0, 20, 320, 40).range(0, 1, 0.37f),
                view(p, "ProgressBar", 0, 40, 320, 60).desc("Loading").state("In progress").range(0, 0, 0),
                view(p, "SeekBar", 0, 60, 320, 80).desc("Balance").range(-10, 10, -2.5f),
                view(p, "EditText", 0, 80, 320, 100).edit().text("bad").error("Not a valid address"),
                // What the label or a flag already says is not repeated.
                view(p, "Button", 0, 100, 320, 120).click().desc("Airplane mode, Off").state("Off"),
                view(p, "Button", 0, 120, 320, 140).click().desc("Connection").state("On"),
                view(p, "Switch", 0, 140, 320, 160).click().check(true).text("Wi-Fi").state("on"),
                view(p, "Switch", 0, 160, 320, 180).click().check(true).text("Charging").state("Turbo is charging"),
                view(p, "TextView", 0, 180, 320, 200).select().text("Chats").state("Selected"),
                // A row keeps its label, and the value in it a line of its own.
                view(p, "LinearLayout", 0, 200, 320, 240).click().add(
                        view(p, "TextView", 0, 200, 320, 220).text("Update.apk"),
                        view(p, "TextView", 0, 220, 100, 240).text("12 MB"),
                        view(p, "ProgressBar", 100, 220, 320, 240).desc("Download").range(0, 100, 37)),
                view(p, "EditText", 0, 240, 320, 260).edit().password().text("hunter2").state("7 characters").error("hunter2 is too short"),
                view(p, "TextView", 0, 260, 320, 280).text("Long").state("0123456789".repeat(13)).error("a\nb"));
        Transcript log = new Transcript();
        A11y a = new A11y();
        a.app("Chat", root);
        log.title("sliders, progress bars, switches and a rejected field");
        log.text(a.capture("{}"));
        log.title("the same as JSON");
        log.text(a.capture("{\"format\":\"json\"}"));
        Golden.check("tree-control-info", log.text());

        // Protected text in a state or an error hides the row, as it does in a label.
        Set<String> hidden = new HashSet<>();
        GuardText.add(hidden, "Your code is 493817");
        ReflectionHelpers.setStaticField(NotificationBridgeService.class, "protectedTexts", GuardText.freeze(hidden));
        a.clear().app("Shade", view(SYSTEM_UI, "FrameLayout", 0, 0, 320, 470).add(
                view(SYSTEM_UI, "TextView", 0, 0, 320, 40).text("Bank").state("Your code is 493817"),
                view(SYSTEM_UI, "EditText", 0, 40, 320, 80).edit().text("Mail").error("Your code is 493817"),
                view(SYSTEM_UI, "TextView", 0, 80, 320, 120).text("Alice")));
        for (String params : new String[] {"{}", "{\"format\":\"json\"}"}) {
            String seen = a.capture(params);
            org.junit.Assert.assertTrue(seen, seen.contains("Alice"));
            org.junit.Assert.assertFalse(seen, seen.contains("493817") || seen.contains("Bank") || seen.contains("Mail"));
        }
        ReflectionHelpers.setStaticField(NotificationBridgeService.class, "protectedTexts", GuardText.freeze(new HashSet<>()));

        // DroidPod's own secrets are blanked out there too.
        String own = BridgeService.PACKAGE;
        Prefs.saveWebhook(TestApp.app(), "https://hooks.example.com/droidpod?token=t0k3n", "s3cr3t-s3cr3t", "");
        a.clear().app("DroidPod", view(own, "FrameLayout", 0, 0, 320, 470).add(
                view(own, "EditText", 0, 0, 320, 40).edit().hint("Webhook").state("s3cr3t-s3cr3t").error("s3cr3t-s3cr3t is wrong")));
        String seen = a.capture("{}") + a.service.find(new JSONObject("{\"hint\":\"Webhook\"}"));
        org.junit.Assert.assertTrue(seen, seen.contains("is wrong"));
        org.junit.Assert.assertFalse(seen, seen.contains("s3cr3t"));
    }

    /** WebView 149 no longer puts these into the text and the state. */
    @Test
    public void groupsHaveNamesAndControlsTheirNewerStates() throws Exception {
        String p = CHAT;
        Node root = view(p, "FrameLayout", 0, 0, 320, 470).add(
                view(p, "ListView", 0, 0, 320, 20).click().scroll().title("Month"),
                Node.of(p, "com.google.android.material.navigation.NavigationView", 0, 20, 320, 40).title("Main menu"),
                // A name of its own comes first.
                view(p, "GridView", 0, 40, 320, 60).desc("Prices").title("Table 1"),
                view(p, "ImageButton", 0, 60, 320, 80).click().tooltip("Archive"),
                view(p, "Button", 0, 80, 320, 100).click().text("Send").tooltip("Send now"),
                view(p, "EditText", 0, 100, 320, 120).edit().title("Not what it holds").newer("IS_REQUIRED", true),
                view(p, "EditText", 0, 120, 320, 140).edit().password().text("hunter2").state("7 characters").newer("IS_REQUIRED", true),
                view(p, "CheckBox", 0, 140, 320, 160).click().check(false).desc("All rows").newer("CHECKED", 2),
                view(p, "CheckBox", 0, 160, 320, 180).click().check(false).desc("All cells").newer("CHECKED", 2).state("Partially Checked"),
                view(p, "CheckBox", 0, 180, 320, 200).click().check(true).desc("Row 1").newer("CHECKED", 1),
                view(p, "Button", 0, 200, 320, 220).click().text("More").newer("EXPANDED_STATE", 1),
                view(p, "Button", 0, 220, 320, 240).click().text("Less").state("3 items").newer("EXPANDED_STATE", 3).newer("IS_REQUIRED", true),
                // Said already.
                view(p, "Button", 0, 240, 320, 260).click().text("Size (required)").newer("IS_REQUIRED", true),
                view(p, "LinearLayout", 0, 260, 320, 300).click().add(
                        view(p, "TextView", 0, 260, 320, 280).text("Colours"),
                        view(p, "RadioGroup", 0, 280, 320, 300).title("Red or blue")),
                // Android's notification shade has such boxes around each notification.
                view(p, "FrameLayout", 0, 300, 320, 320).longClick().newer("EXPANDED_STATE", 1).add(
                        view(p, "TextView", 0, 300, 320, 320).text("Backup is done")));
        A11y a = new A11y();
        a.app("Chat", root);
        String tree = a.capture("{}");
        for (String line : new String[] {
                "ListView \"Month\" click scroll [0,0", "NavigationView \"Main menu\" [0,20", "GridView desc=\"Prices\" [0,40",
                "ImageButton \"Archive\" click [0,60", "Button \"Send\" click [0,80", "EditText state=\"required\" edit [0,100",
                "EditText state=\"required\" edit password(filled) [0,120",
                "CheckBox desc=\"All rows\" state=\"partially checked\" click [0,140",
                "CheckBox desc=\"All cells\" state=\"Partially Checked\" click [0,160",
                "CheckBox desc=\"Row 1\" click checked [0,180",
                "Button \"More\" state=\"collapsed\" click [0,200", "Button \"Less\" state=\"3 items, expanded, required\" click [0,220",
                "Button \"Size (required)\" click [0,240", "LinearLayout \"Colours | Red or blue\" click [0,260"}) {
            org.junit.Assert.assertTrue(line + "\n" + tree, tree.contains(line));
        }
        org.junit.Assert.assertFalse("a box without a name does not tell:\n" + tree, tree.contains("FrameLayout state="));

        org.json.JSONArray nodes = a.service.captureScreen(new JSONObject("{\"format\":\"json\"}")).getJSONArray("nodes");
        for (JSONObject n : new JSONObject[] {named(nodes, "All rows"), a.service.find(new JSONObject("{\"desc\":\"All rows\"}"))
                .getJSONArray("matches").getJSONObject(0)}) {
            org.junit.Assert.assertEquals("partially checked", n.getString("state"));
            org.junit.Assert.assertFalse("neither true nor false: " + n, n.has("checked"));
        }
        org.junit.Assert.assertTrue(named(nodes, "Row 1").getBoolean("checked"));
        org.junit.Assert.assertEquals("collapsed", named(nodes, "More").getString("state"));
        org.junit.Assert.assertEquals("Month", named(nodes, "Month").getString("text"));
    }

    private static JSONObject named(org.json.JSONArray nodes, String name) throws Exception {
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.getJSONObject(i);
            if (name.equals(n.optString("text")) || name.equals(n.optString("desc"))) return n;
        }
        throw new AssertionError(name + " is not in " + nodes);
    }

    /** A bar that moves is still the same bar, and never keeps the screen from counting as settled. */
    @Test
    public void movingValueChangesNeitherIdsNorFingerprint() throws Exception {
        A11y a = new A11y();
        Node bar = view(CHAT, "ProgressBar", 0, 0, 320, 40).desc("Download").state("37%").range(0, 100, 37);
        a.app("Chat", view(CHAT, "FrameLayout", 0, 0, 320, 470).scroll().add(bar));
        org.junit.Assert.assertTrue(a.capture("{}").contains("value=37/0..100"));
        Method scan = PhoneAccessibilityService.class.getDeclaredMethod(
                "scan", AccessibilityNodeInfo.class, String.class, boolean.class);
        scan.setAccessible(true);
        Method layout = PhoneAccessibilityService.class.getDeclaredMethod(
                "layoutSignature", PhoneAccessibilityService.Watch.class, java.util.Map.class);
        layout.setAccessible(true);
        AccessibilityNodeInfo held = held(a, 1002);
        Object before = scan.invoke(null, held, null, false);
        Object layoutBefore = layout.invoke(a.service, null, null);
        for (AccessibilityNodeInfo n : new AccessibilityNodeInfo[] {held, bar.info}) {
            n.setStateDescription("38%");
            n.setError("Paused");
            n.setRangeInfo(new AccessibilityNodeInfo.RangeInfo(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT, 0, 100, 38));
        }
        org.junit.Assert.assertTrue(resolve(a, 1002), resolve(a, 1002).contains("ProgressBar"));
        org.junit.Assert.assertEquals((Object) ReflectionHelpers.getField(before, "fingerprint"),
                ReflectionHelpers.getField(scan.invoke(null, held, null, false), "fingerprint"));
        org.junit.Assert.assertEquals(layoutBefore, layout.invoke(a.service, null, null));
        org.junit.Assert.assertTrue(a.capture("{}").contains("value=38/0..100 error=\"Paused\""));
    }

    @Test
    public void tooMuchForOneTree() throws Exception {
        String p = CHAT;
        Node messages = view(p, "RecyclerView", 0, 40, 320, 420).scroll();
        for (int i = 0; i < 40; i++) {
            messages.add(view(p, "TextView", 0, 40 + i * 9, 320, 49 + i * 9).text("message " + i));
        }
        Node root = view(p, "FrameLayout", 0, 0, 320, 470).add(
                view(p, "ImageButton", 0, 0, 40, 40).click().desc("Back"),
                view(p, "TextView", 40, 0, 320, 40).text("Alice"),
                messages,
                view(p, "EditText", 0, 420, 270, 470).edit().click().hint("Message"),
                view(p, "ImageButton", 270, 420, 320, 470).click().desc("Send"),
                view(p, "TextView", 0, 340, 320, 349).text("jump to latest").click());
        Transcript log = new Transcript();
        A11y a = new A11y();
        a.app("Chat", root);
        log.title("a chat of 40 messages, 12 nodes allowed");
        log.text(a.capture("{\"max_nodes\":12}"));
        log.title("fewer than 10 allowed is 10");
        log.text(a.capture("{\"max_nodes\":1}"));
        log.title("the default allows 120, so all 46 fit");
        log.text(a.captureSummary("{}"));

        Node deep = view(p, "FrameLayout", 0, 0, 320, 470);
        Node at = deep;
        for (int i = 1; i <= 70; i++) {
            Node next = view(p, "FrameLayout", 0, 0, 320, 470).id("level_" + i);
            at.add(next);
            at = next;
        }
        at.add(view(p, "Button", 0, 0, 100, 40).click().text("too deep to see"));
        a.clear().app("Deep", deep);
        log.title("70 levels of nesting, 400 nodes allowed: it stops at level 60");
        String out = a.capture("{\"max_nodes\":400}");
        String[] lines = out.split("\n");
        log.text(lines[0] + "\n" + lines[1] + "\n    ...\n" + lines[lines.length - 1] + "\n");

        Node wide = view(p, "FrameLayout", 0, 0, 320, 470);
        for (int i = 0; i < 2100; i++) {
            wide.add(view(p, "TextView", 0, 0, 100, 40).text("item " + i));
        }
        a.clear().app("Wide", wide);
        log.title("2100 views under one parent: reading stops after 2000, and 300 is the most a tree holds");
        log.text(a.captureSummary("{\"max_nodes\":5000}"));
        Golden.check("tree-cap", log.text());
    }

    /** What one client did is not for another to read, with the guard on or off. */
    @Test
    public void ownerOnlyViewsAreLeftOut() throws Exception {
        // find waits for a screen that has just changed; the clock here only moves when told to.
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(5));
        String own = BridgeService.PACKAGE;
        A11y a = new A11y();
        a.app("DroidPod", view(own, "FrameLayout", 0, 0, 320, 470).add(
                view(own, "TextView", 0, 0, 320, 40).text("Recent activity"),
                view(own, "LinearLayout", 0, 40, 320, 400).id(own + ":id/activity_log").add(
                        view(own, "ListView", 0, 40, 320, 400).scroll().add(
                                view(own, "TextView", 0, 40, 320, 80).text("Other Agent tapped"))),
                view(own, "LinearLayout", 0, 80, 320, 400).id(own + ":id/connection_diagnostics").add(
                        view(own, "TextView", 0, 80, 320, 140).text("Diagnostic sample")),
                view(own, "TextView", 0, 400, 160, 440).text("Last: Other Agent").id(own + ":id/activity_log")));
        for (boolean guard : new boolean[] {true, false}) {
            TestApp.prefs().edit().putBoolean("sensitive_guard", guard).commit();
            for (String params : new String[] {"{}", "{\"format\":\"json\",\"only_interactive\":false}"}) {
                String seen = a.capture(params);
                org.junit.Assert.assertTrue(seen, seen.contains("Recent activity"));
                org.junit.Assert.assertFalse(seen, seen.contains("Other Agent") || seen.contains("Diagnostic sample") || seen.contains("hidden_protected"));
            }
            org.junit.Assert.assertEquals(0, a.service.find(new JSONObject("{\"text\":\"Diagnostic sample\"}")).getInt("count"));
            org.junit.Assert.assertEquals(0, a.service.find(new JSONObject("{\"text\":\"Other Agent tapped\"}")).getInt("count"));
        }
        // The same id in another app is that app's own business.
        a.clear();
        a.app("Chat", view(CHAT, "FrameLayout", 0, 0, 320, 470).add(
                view(CHAT, "TextView", 0, 0, 320, 40).text("Alice").id(own + ":id/activity_log")));
        org.junit.Assert.assertTrue(a.capture("{}").contains("Alice"));
    }

    /** "Add to Inbox" looks like any button, and an agent only learned from a refused tap that it is the owner's. */
    @Test
    public void aTreeOfDroidPodsOwnWindowSaysSo() throws Exception {
        String own = BridgeService.PACKAGE;
        A11y a = new A11y();
        a.app("DroidPod Inbox", view(own, "FrameLayout", 0, 0, 320, 470).add(
                view(own, "Button", 0, 400, 160, 440).click().text("Add to Inbox")));
        for (String params : new String[] {"{}", "{\"format\":\"json\"}"}) {
            JSONObject screen = a.service.captureScreen(new JSONObject(params));
            org.junit.Assert.assertTrue(screen.toString(), screen.toString().contains("Add to Inbox"));
            org.junit.Assert.assertTrue(screen.toString(), screen.optBoolean("owner_only"));
        }
        a.clear();
        a.app("Chat", view(CHAT, "FrameLayout", 0, 0, 320, 470).add(
                view(CHAT, "Button", 0, 400, 160, 440).click().text("Add to Inbox")));
        org.junit.Assert.assertFalse(a.service.captureScreen(new JSONObject()).has("owner_only"));
    }

    private static boolean isPicture(A11y a, String line, Node... kids) throws Exception {
        a.clear().app("App", view(CHAT, "FrameLayout", 0, 0, 320, 470).add(kids));
        String mark = " (a picture: phone_screenshot shows it)";
        String tree = a.service.captureScreen(new JSONObject()).getString("tree");
        org.junit.Assert.assertTrue("more than one: " + tree, tree.split(java.util.regex.Pattern.quote(mark), -1).length <= 2);
        for (String s : tree.split("\n")) if (s.contains("] " + line)) return s.endsWith(mark);
        return false;
    }

    /** The tree went from the line above a plan to the one below it, as if nothing were between them. */
    @Test
    public void aLargePictureWithoutWordsIsNamed() throws Exception {
        A11y a = new A11y();
        Node above = view(CHAT, "TextView", 0, 0, 320, 40).text("Write on the form"), undo = view(CHAT, "Button", 0, 440, 80, 470).click().text("Undo");
        for (String cls : new String[] {"android.widget.Image", "android.view.SurfaceView", "org.maps.MapSurfaceView", "android.view.TextureView"}) {
            Node canvas = Node.of(CHAT, cls, 0, 40, 320, 440);
            String shown = ScreenTree.shortClass(cls);
            org.junit.Assert.assertTrue(cls, isPicture(a, shown + " [0,40,320,440]", above, canvas, undo));
            // Buttons over it change nothing.
            org.junit.Assert.assertTrue(cls, isPicture(a, shown, above, canvas, view(CHAT, "Button", 280, 40, 320, 80).click().text("Fit")));
            org.junit.Assert.assertFalse("small", isPicture(a, shown, above, Node.of(CHAT, cls, 0, 40, 320, 110), undo));
            org.junit.Assert.assertFalse("says what it is", isPicture(a, shown, above, Node.of(CHAT, cls, 0, 40, 320, 440).desc("City map"), undo));
        }
        org.junit.Assert.assertTrue("a canvas with a text for old browsers", isPicture(a, "Image", above,
                Node.of(CHAT, "android.widget.Image", 0, 40, 320, 440).add(view(CHAT, "TextView", 0, 40, 320, 60).text("Your browser cannot show this plan"))));
        Node large = Node.of(CHAT, "android.widget.Image", 0, 40, 320, 300), small = Node.of(CHAT, "android.widget.Image", 0, 300, 320, 440);
        org.junit.Assert.assertTrue(isPicture(a, "Image [0,40,320,300]", above, small, large));

        // A photo or a month an app draws itself, but not what lies under or around words, nor a decoration.
        for (Node n : new Node[] {view(CHAT, "ImageView", 0, 40, 320, 440), Node.of(CHAT, "android.view.View", 0, 40, 320, 440).click()}) {
            String shown = ScreenTree.shortClass(n.info.getClassName());
            org.junit.Assert.assertTrue(shown, isPicture(a, shown, above, n, undo));
            org.junit.Assert.assertFalse(shown, isPicture(a, shown, above, n, view(CHAT, "TextView", 20, 100, 200, 140).text("Welcome")));
            n.info.setBoundsInScreen(new Rect(0, 40, 320, 260));
            org.junit.Assert.assertFalse(shown, isPicture(a, shown, above, n, undo));
        }
        // An empty list, the rest of a short page and a plain view are just empty.
        for (Node n : new Node[] {view(CHAT, "ListView", 0, 40, 320, 440).scroll(), Node.of(CHAT, "android.view.View", 0, 40, 320, 440),
                view(CHAT, "FrameLayout", 0, 40, 320, 440).click()}) {
            org.junit.Assert.assertFalse(isPicture(a, ScreenTree.shortClass(n.info.getClassName()), above, n, undo));
        }
    }

    private static Node page(String role, String cls, int l, int t, int r, int b) {
        Node n = Node.of(CHAT, cls, l, t, r, b);
        n.info.getExtras().putString("AccessibilityNodeInfo.chromeRole", role);
        return n;
    }

    /** Samsung Internet draws every page on a SurfaceView. With the page's words in the tree that is no reason for a picture. */
    @Test
    public void whatABrowserDrawsItsPageOnIsNoPicture() throws Exception {
        A11y a = new A11y();
        // An app of its own can have a map under such a page.
        org.junit.Assert.assertTrue(isPicture(a, "SurfaceView", Node.of(CHAT, "android.view.SurfaceView", 0, 0, 320, 470),
                page("rootWebArea", "android.webkit.WebView", 0, 40, 320, 440).add(page("button", "android.widget.Button", 0, 400, 320, 440).text("Scan"))));
        android.content.ComponentName main = new android.content.ComponentName(CHAT, CHAT + ".Main");
        android.content.IntentFilter browser = new android.content.IntentFilter(android.content.Intent.ACTION_MAIN);
        browser.addCategory(android.content.Intent.CATEGORY_APP_BROWSER);
        browser.addCategory(android.content.Intent.CATEGORY_DEFAULT);
        shadowOf(TestApp.app().getPackageManager()).addActivityIfNotPresent(main);
        shadowOf(TestApp.app().getPackageManager()).addIntentFilterForActivity(main, browser);
        for (boolean reads : new boolean[] {true, false}) {
            for (boolean canvas : new boolean[] {false, true}) {
                Node web = page("rootWebArea", "android.webkit.WebView", 0, 40, 320, 440);
                if (reads) web.add(page("staticText", "android.widget.TextView", 0, 40, 320, 60).text("Welcome"));
                if (canvas) web.add(page("canvas", "android.widget.Image", 0, 60, 320, 440));
                Node surface = Node.of(CHAT, "android.view.SurfaceView", 0, 0, 320, 470);
                org.junit.Assert.assertEquals(reads + " " + canvas, !reads && !canvas, isPicture(a, "SurfaceView", surface, web));
                if (canvas) org.junit.Assert.assertTrue(isPicture(a, "Image", surface, web));
            }
        }
        // A map beside a page of help is one.
        org.junit.Assert.assertTrue(isPicture(a, "SurfaceView", Node.of(CHAT, "android.view.SurfaceView", 0, 0, 320, 300),
                page("rootWebArea", "android.webkit.WebView", 0, 300, 320, 470).add(page("staticText", "android.widget.TextView", 0, 300, 320, 320).text("Help"))));
    }

    /** A browser left the text of a large part of an article out, and the lines around it looked like all there is. */
    @Test
    public void aLargeEmptyPartOfAPageIsNamed() throws Exception {
        A11y a = new A11y();
        String mark = "View [0,60,320,300] (nothing to read in it: phone_screenshot shows what is there; if that is text, reload the page)";
        for (String what : new String[] {"empty", "small", "words over it", "a picture in it", "narrow", "an app's own", "nothing else", "bars over it",
                "more of it below", "lines from the top down"}) {
            Node web = page("rootWebArea", "android.webkit.WebView", 0, 0, 320, 470);
            if (!what.equals("nothing else")) web.add(page("staticText", "android.widget.TextView", 0, 0, 320, 50).text("In this article"));
            Node part = what.equals("an app's own") ? Node.of(CHAT, "android.view.View", 0, 60, 320, 300)
                    : page("genericContainer", "android.view.View", 0, 60, what.equals("narrow") ? 100 : 320, what.equals("small") ? 90 : 300);
            if (what.equals("a picture in it")) part.add(page("image", "android.widget.Image", 0, 60, 320, 300));
            web.add(part);
            if (what.equals("bars over it")) {
                web.add(page("link", "android.view.View", 0, 70, 100, 90).text("Menu"), page("link", "android.view.View", 0, 95, 100, 115).text("Search"),
                        page("button", "android.widget.Button", 260, 270, 310, 290).text("Top"));
            }
            if (what.equals("more of it below")) part.add(page("staticText", "android.widget.TextView", 0, 300, 320, 300).text("Later").invisible());
            for (int y = 62; what.equals("lines from the top down") && y < 180; y += 30) {
                web.add(page("staticText", "android.widget.TextView", 0, y, 320, y + 25).text("Line " + y));
            }
            if (what.equals("words over it")) web.add(page("staticText", "android.widget.TextView", 0, 100, 320, 120).text("One"));
            a.clear().app("Browser", view(CHAT, "FrameLayout", 0, 0, 320, 470).add(web));
            String tree = a.service.captureScreen(new JSONObject()).getString("tree");
            boolean named = what.equals("empty") || what.equals("nothing else") || what.equals("bars over it");
            org.junit.Assert.assertEquals(what + ": " + tree, named, tree.contains(mark));
            org.junit.Assert.assertEquals(what + ": " + tree, named, tree.contains("nothing to read in it"));
        }
    }

    @Test
    public void whatIsLeftOut() throws Exception {
        Transcript log = new Transcript();
        A11y a = new A11y();
        Prefs.getPairingCode(TestApp.app());

        log.title("nothing on screen");
        log.text(a.capture("{}"));
        log.text(a.capture("{\"format\":\"json\"}"));

        Node vault = view(VAULT, "FrameLayout", 0, 0, 320, 470).add(
                view(VAULT, "TextView", 0, 0, 320, 40).text("Master password"));
        a.app("Bitwarden", vault);
        log.title("a password manager is in front");
        log.text(a.capture("{}"));
        log.text(a.capture("{\"format\":\"json\"}"));
        TestApp.prefs().edit().putBoolean("sensitive_guard", false).commit();
        log.title("the same with Sensitive App Guard off");
        log.text(a.capture("{}"));
        TestApp.prefs().edit().putBoolean("sensitive_guard", true).commit();

        a.clear();
        Node chat = view(CHAT, "FrameLayout", 0, 0, 320, 235).add(
                view(CHAT, "TextView", 0, 0, 320, 40).text("Alice"),
                view(VAULT, "FrameLayout", 0, 40, 320, 100).add(
                        view(VAULT, "TextView", 0, 40, 320, 100).text("Autofill with Bitwarden")),
                view(CHAT, "Button", 0, 100, 100, 140).click().text("Send"));
        a.app("Chat", chat);
        log.title("a password manager's view inside another app's window");
        log.text(a.capture("{}"));
        a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Bitwarden", new Rect(0, 235, 320, 470),
                view(VAULT, "FrameLayout", 0, 235, 320, 470));
        log.title("a password manager in the other half of a split screen");
        log.text(a.capture("{}"));

        a.clear();
        Set<String> hidden = new HashSet<>();
        GuardText.add(hidden, "Your code is 493817");
        GuardText.add(hidden, "Bitwarden");
        ReflectionHelpers.setStaticField(NotificationBridgeService.class, "protectedTexts", GuardText.freeze(hidden));
        Node shade = view(SYSTEM_UI, "FrameLayout", 0, 0, 320, 470).add(
                view(SYSTEM_UI, "TextView", 0, 0, 320, 30).text("Notifications"),
                view(SYSTEM_UI, "FrameLayout", 0, 30, 320, 90).click().add(
                        view(SYSTEM_UI, "TextView", 0, 30, 320, 50).text("Bitwarden"),
                        view(SYSTEM_UI, "TextView", 0, 50, 320, 90).text("Your code is 493817")),
                view(SYSTEM_UI, "FrameLayout", 0, 90, 320, 150).click().add(
                        view(SYSTEM_UI, "TextView", 0, 90, 320, 110).text("Alice"),
                        view(SYSTEM_UI, "TextView", 0, 110, 320, 150).text("See you at 7")),
                view(SYSTEM_UI, "ImageView", 0, 150, 40, 190).desc("your code is 493817"),
                view(SYSTEM_UI, "EditText", 0, 190, 320, 230).edit().hint("Your code is 493817"));
        Node under = view(CHAT, "FrameLayout", 0, 0, 320, 470).add(
                view(CHAT, "TextView", 0, 0, 320, 40).text("Your code is 493817"));
        AccessibilityWindowInfo shadeWindow =
                a.window(AccessibilityWindowInfo.TYPE_SYSTEM, "Notification shade", new Rect(0, 0, 320, 470), shade);
        shadowOf(shadeWindow).setFocused(true);
        AccessibilityWindowInfo chatWindow =
                a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Chat", new Rect(0, 0, 320, 470), under);
        log.title("the notification shade over a chat, with a password manager's notification in it");
        log.text(a.capture("{}"));
        log.text(a.capture("{\"format\":\"json\",\"only_interactive\":false}"));
        shadowOf(shadeWindow).setFocused(false);
        log.title("the shade loses focus: the app window is read, where the same words are the app's own");
        log.text(a.capture("{}"));
        ReflectionHelpers.setStaticField(NotificationBridgeService.class, "protectedTexts", GuardText.freeze(new HashSet<>()));

        a.clear();
        String own = BridgeService.PACKAGE;
        Prefs.saveWebhook(TestApp.app(), "https://hooks.example.com/droidpod?token=t0k3n", "s3cr3t-s3cr3t", "");
        Node droidpod = view(own, "FrameLayout", 0, 0, 320, 470).add(
                view(own, "TextView", 0, 0, 320, 40).text("Pairing code"),
                view(own, "TextView", 0, 40, 320, 80).text("123 456").desc("Pairing code 123456"),
                view(own, "EditText", 0, 80, 320, 120).edit().text("https://hooks.example.com/droidpod?token=t0k3n"),
                view(own, "EditText", 0, 120, 320, 160).edit().hint("s3cr3t-s3cr3t").showingHint().text("s3cr3t-s3cr3t"),
                view(own, "Button", 0, 160, 320, 200).click().text("Pause"));
        a.app("DroidPod", droidpod);
        log.title("DroidPod's own screen: the code and the webhook are blanked out");
        log.text(a.capture("{}"));
        a.clear().app("Chat", view(CHAT, "FrameLayout", 0, 0, 320, 470).add(
                view(CHAT, "TextView", 0, 0, 320, 40).text("My code is 123456")));
        log.title("the same digits in another app are that app's own");
        log.text(a.capture("{}"));

        a.clear();
        AccessibilityWindowInfo ime = a.window(AccessibilityWindowInfo.TYPE_INPUT_METHOD, "Keyboard",
                new Rect(0, 300, 320, 470), view("com.example.keyboard", "FrameLayout", 0, 300, 320, 470));
        a.window(AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY, AgentOverlay.WINDOW_TITLE, new Rect(0, 0, 320, 470), null);
        a.window(AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY, "Some other overlay", new Rect(0, 0, 320, 470),
                view(own, "FrameLayout", 0, 0, 320, 470));
        a.window(AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY, "Magnifier", new Rect(0, 0, 50, 50),
                view("com.example.magnifier", "FrameLayout", 0, 0, 50, 50));
        a.window(AccessibilityWindowInfo.TYPE_SYSTEM, "Status bar", new Rect(0, 0, 320, 24),
                view(SYSTEM_UI, "FrameLayout", 0, 0, 320, 24));
        a.window(AccessibilityWindowInfo.TYPE_SYSTEM, "Navigation bar", new Rect(0, 446, 320, 470), null);
        a.window(AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER, "A title that is longer than sixty characters, which is where it is cut",
                new Rect(0, 233, 320, 237), null);
        a.app("Chat", view(CHAT, "FrameLayout", 0, 24, 320, 300).add(
                view(CHAT, "EditText", 0, 260, 320, 300).edit().focus().hint("Message")));
        log.title("eight windows: DroidPod's overlays are not listed, five of the others and every app are, the keyboard is noticed");
        log.text(a.capture("{}"));
        shadowOf(ime).setBoundsInScreen(new Rect());
        log.title("a keyboard window without a size does not count as showing");
        log.text(a.captureSummary("{}"));
        Golden.check("tree-left-out", log.text());
    }

    @Test
    public void whichWindowIsRead() throws Exception {
        Transcript log = new Transcript();
        A11y a = new A11y();
        Node chat = view(CHAT, "FrameLayout", 0, 0, 320, 470).add(view(CHAT, "Button", 0, 0, 100, 40).click().text("Send"));
        Node dialog = view(SETTINGS, "FrameLayout", 40, 100, 280, 300).add(
                view(SETTINGS, "Button", 40, 260, 280, 300).click().text("Allow"));
        Node bar = view(SYSTEM_UI, "FrameLayout", 0, 0, 320, 24).add(view(SYSTEM_UI, "TextView", 0, 0, 60, 24).text("12:00"));

        AccessibilityWindowInfo barWindow = a.window(AccessibilityWindowInfo.TYPE_SYSTEM, "Status bar", new Rect(0, 0, 320, 24), bar);
        AccessibilityWindowInfo dialogWindow =
                a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Permission", new Rect(40, 100, 280, 300), dialog);
        AccessibilityWindowInfo chatWindow = a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Chat", new Rect(0, 0, 320, 470), chat);

        log.title("Android names no active root and no window has focus: the first app window");
        log.text(a.capture("{}"));
        shadowOf(chatWindow).setFocused(true);
        log.title("the chat has focus");
        log.text(a.capture("{}"));
        shadowOf(chatWindow).setActive(true);
        shadowOf(chatWindow).setFocused(false);
        shadowOf(barWindow).setFocused(true);
        log.title("the chat is active, the status bar has focus: the tree is the bar's, the package the chat's");
        log.text(a.capture("{}"));
        shadowOf(a.service).setRootInActiveWindow(dialog.info);
        log.title("Android names the dialog's root as the active one");
        log.text(a.capture("{}"));

        a.clear();
        a.window(AccessibilityWindowInfo.TYPE_SYSTEM, "Lock screen", new Rect(0, 0, 320, 470),
                view(SYSTEM_UI, "FrameLayout", 0, 0, 320, 470).add(view(SYSTEM_UI, "TextView", 0, 0, 320, 40).text("Swipe up to unlock")));
        log.title("only a system window: the last app seen in front is still the package");
        log.text(a.capture("{}"));
        a.clear();
        a.window(AccessibilityWindowInfo.TYPE_APPLICATION, "Empty", new Rect(0, 0, 320, 470), null);
        log.title("an app window without content");
        log.text(a.capture("{}"));
        Golden.check("tree-windows", log.text());
    }

    @Test
    public void nodeIds() throws Exception {
        Transcript log = new Transcript();
        A11y a = new A11y();
        Node send = view(CHAT, "Button", 0, 0, 100, 40).click().text("Send").desc("Send message").id(CHAT + ":id/send");
        Node box = view(CHAT, "EditText", 0, 40, 320, 80).edit().text("hello");
        Node secret = view(CHAT, "EditText", 0, 80, 320, 120).edit().password().text("hunter2");
        Node title = view(CHAT, "TextView", 0, 120, 320, 160).text("Alice");
        Node root = view(CHAT, "FrameLayout", 0, 0, 320, 470).add(send, box, secret, title);
        a.app("Chat", root);

        log.title("ids count up within a tree, and every tree starts a new thousand");
        log.text(a.capture("{}"));
        log.text(a.capture("{\"format\":\"json\"}"));
        log.text("  tree_gen_base: " + TestApp.prefs().getInt("tree_gen_base", -1) + "\n");
        log.text(a.capture("{}"));

        log.title("which ids still name a view (the latest tree is the 3000s)");
        log.text(resolve(a, 1002) + resolve(a, 2002) + resolve(a, 3001) + resolve(a, 3004) + resolve(a, 3005)
                + resolve(a, 3000) + resolve(a, 0) + resolve(a, -1) + resolve(a, 103002));
        InputPauseGuard.beforeInput(a.service);
        log.text("  after an input:\n" + resolve(a, 1002) + resolve(a, 2002) + resolve(a, 3001));

        log.title("after the views change");
        // Robolectric hands the service copies of the nodes, so each change is made on the copy it kept.
        AccessibilityNodeInfo heldSend = held(a, 3001);
        AccessibilityNodeInfo heldTitle = held(a, 3004);
        held(a, 3002).setText("hello there");
        held(a, 3003).setText("");
        log.text("  the field's text changed: " + resolve(a, 3002).trim() + "\n");
        log.text("  the password was cleared: " + resolve(a, 3003).trim() + "\n");
        heldTitle.setText("Bob");
        log.text("  the title's text changed: " + resolve(a, 3004).trim() + "\n");
        heldTitle.setText("Alice");
        log.text("  and changed back: " + resolve(a, 3004).trim() + "\n");
        heldSend.setContentDescription("Send");
        log.text("  the button's description changed: " + resolve(a, 3001).trim() + "\n");
        heldSend.setContentDescription("Send message");
        heldSend.setViewIdResourceName(CHAT + ":id/send_button");
        log.text("  the button's id changed: " + resolve(a, 3001).trim() + "\n");
        heldSend.setViewIdResourceName(CHAT + ":id/send");
        heldSend.setClassName("android.widget.ImageButton");
        log.text("  the button's class changed: " + resolve(a, 3001).trim() + "\n");
        heldSend.setClassName("android.widget.Button");
        heldSend.setClickable(false);
        heldSend.setBoundsInScreen(new Rect(0, 0, 50, 20));
        log.text("  the button moved and cannot be clicked: " + resolve(a, 3001).trim() + "\n");
        heldSend.setVisibleToUser(false);
        log.text("  the button is off screen: " + resolve(a, 3001).trim() + "\n");
        heldSend.setVisibleToUser(true);
        shadowOf(heldSend).setRefreshReturnValue(false);
        log.text("  the button is gone: " + resolve(a, 3001).trim() + "\n");
        shadowOf(heldSend).setRefreshReturnValue(true);

        Node other = view(SETTINGS, "FrameLayout", 0, 0, 320, 470);
        a.clear().app("Settings", other);
        log.text("  another window is in front: " + resolve(a, 3001).trim() + "\n");
        a.clear();
        log.text("  nothing is in front: " + resolve(a, 3001).trim() + "\n");
        Golden.check("tree-node-ids", log.text());
    }

    /** The node the service kept for an id of its latest tree. */
    private static AccessibilityNodeInfo held(A11y a, int nodeId) {
        Object tree = ReflectionHelpers.getField(a.service, "current");
        List<?> entries = ReflectionHelpers.getField(tree, "entries");
        return ReflectionHelpers.getField(entries.get(nodeId % 1000 - 1), "node");
    }

    /** What the service makes of a node id a client sends back. */
    private static String resolve(A11y a, int nodeId) throws Exception {
        Method m = PhoneAccessibilityService.class.getDeclaredMethod("resolveNode", int.class);
        m.setAccessible(true);
        try {
            AccessibilityNodeInfo n = (AccessibilityNodeInfo) m.invoke(a.service, nodeId);
            return "  " + nodeId + " -> " + n.getClassName() + " " + ScreenDump.quote(n.getText()) + "\n";
        } catch (InvocationTargetException e) {
            if (!(e.getCause() instanceof BridgeException)) throw e;
            return "  " + nodeId + " -> " + ((BridgeException) e.getCause()).toJson(true) + "\n";
        }
    }
}
