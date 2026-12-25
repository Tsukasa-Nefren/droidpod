package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.robolectric.Shadows.shadowOf;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.Collections;
import java.util.Map;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

/** Which app a window belongs to is asked once: each question waits for the main thread of that app. */
@RunWith(RobolectricTestRunner.class)
@Config(shadows = {SlowApps.Window.class, SlowApps.View.class, SlowApps.Service.class})
public class WindowNamesTest {
    private static final String APP = "com.example.app";
    private static final String NEXT = "com.example.next";
    private static final String VAULT = "com.x8bit.bitwarden";
    private static final int APPLICATION = AccessibilityWindowInfo.TYPE_APPLICATION;

    @Before
    public void installedSetUpAndLive() {
        TestApp.reset();
        A11y.reset();
        SlowApps.reset();
        TestApp.prefs().edit().putBoolean(Prefs.KEY_SETUP_COMPLETED, true).putBoolean(Prefs.KEY_SENSITIVE_GUARD, true)
                .putString(Prefs.KEY_GUARD_APPS, VAULT).commit();
    }

    private static Node page(String pkg) {
        return Node.of(pkg, "android.widget.FrameLayout", 0, 0, 320, 470)
                .add(Node.of(pkg, "android.widget.Button", 0, 0, 320, 50).text("Send").click());
    }

    private static void refuses(A11y a, String code) {
        try {
            a.service.guardScreen(true);
            fail("not refused");
        } catch (BridgeException e) {
            assertEquals(code, e.code);
        }
    }

    @Test
    public void aGuardCheckAsksEachWindowOnce() throws Exception {
        A11y a = new A11y();
        a.app("App", page(APP));
        a.window(APPLICATION, "Next", new Rect(0, 235, 320, 470), page(NEXT));
        a.service.guardScreen(true);
        assertEquals(1, SlowApps.asked(APP));
        assertEquals(1, SlowApps.asked(NEXT));
        for (int i = 0; i < 5; i++) a.service.guardScreen(true);
        a.service.fillStatus(new JSONObject());
        assertEquals(0, SlowApps.asked(APP));
        assertEquals(0, SlowApps.asked(NEXT));
    }

    @Test
    public void aProtectedAppIsRefusedAtTheFirstCheckAfterItsWindowCame() throws Exception {
        A11y a = new A11y();
        a.app("App", page(APP));
        a.service.guardScreen(true);
        a.window(APPLICATION, "Vault", new Rect(0, 235, 320, 470), page(VAULT));
        refuses(a, "blocked_app");
        a.clear().app("App", page(APP));
        a.service.guardScreen(true);
        a.app("DroidPod", page(BridgeService.PACKAGE));
        refuses(a, "protected_ui");
    }

    /** A new window shows nothing for a moment, or its app does not answer. Neither is its name. */
    @Test
    public void noAnswerIsNotRemembered() throws Exception {
        A11y a = new A11y();
        a.app("App", page(APP));
        Node vault = page(VAULT);
        AccessibilityWindowInfo w = a.window(APPLICATION, "", new Rect(0, 235, 320, 470), null);
        a.service.guardScreen(true);
        shadowOf(w).setRoot(vault.info);
        SlowApps.takes(VAULT, SlowApps.NEVER);
        assertNull(a.service.sensitiveOnScreen());
        SlowApps.takes(VAULT, 0);
        refuses(a, "blocked_app");
        SlowApps.takes(VAULT, SlowApps.NEVER);
        refuses(a, "blocked_app");
    }

    /** Android hides every app while it asks something. A window that comes back is the same app's, whether that answers or not. */
    @Test
    public void aWindowThatComesBackIsNotAskedForItsName() throws Exception {
        A11y a = new A11y();
        AccessibilityWindowInfo w = a.app("App", page(APP));
        a.service.guardScreen(true);
        shadowOf(a.service).setWindows(Collections.emptyList());
        a.service.guardScreen(true);
        SlowApps.asked(APP);
        SlowApps.takes(APP, SlowApps.NEVER);
        shadowOf(a.service).setWindows(Collections.singletonList(w));
        a.service.guardScreen(true);
        assertTrue(a.service.isNamed(w.getId()));
        assertEquals(0, SlowApps.asked(APP));

        w = a.clear().app("Vault", page(VAULT));
        refuses(a, "blocked_app");
        a.clear().app("Next", page(NEXT));
        a.service.guardScreen(true);
        shadowOf(w).setRoot(null);
        shadowOf(a.service).setWindows(Collections.singletonList(w));
        assertTrue("before anything looked at the windows", a.service.isProtectedListed());
        refuses(a, "blocked_app");
    }

    @Test
    public void namesGoWithTheConnection() throws Exception {
        for (boolean hidden : new boolean[] {false, true}) {
            A11y a = new A11y();
            AccessibilityWindowInfo w = a.app("App", page(APP));
            a.service.guardScreen(true);
            if (hidden) shadowOf(a.service).setWindows(Collections.emptyList());
            a.service.guardScreen(true);
            shadowOf(w).setRoot(page(VAULT).info);
            shadowOf(a.service).setWindows(Collections.singletonList(w));
            ReflectionHelpers.callInstanceMethod(a.service, "onServiceConnected");
            refuses(a, "blocked_app");
        }
    }

    private static boolean isKept(A11y a, int window) {
        return ReflectionHelpers.callInstanceMethod(a.service, "nameOf", ClassParameter.from(int.class, window)) != null;
    }

    @Test
    public void onlySoManyNamesOfWindowsThatWentAreKept() throws Exception {
        A11y a = new A11y();
        int first = a.app("App", page(APP)).getId(), last = first;
        a.service.guardScreen(true);
        for (int i = 0; i < PhoneAccessibilityService.LEFT_APPS; i++) {
            assertTrue(isKept(a, first));
            last = a.clear().app("App", page(APP)).getId();
            a.service.guardScreen(true);
        }
        a.clear().service.guardScreen(true);
        assertTrue(isKept(a, last));
        assertTrue("asked for last", isKept(a, first));
        assertFalse(isKept(a, first + 1));
        assertEquals(PhoneAccessibilityService.LEFT_APPS,
                ReflectionHelpers.<Map<?, ?>>getField(a.service, "leftApps").size());
    }

    /** A window that closes is listed for a while and shows nothing: it keeps its name but stands for no app. */
    @Test
    public void aClosingWindowIsNotTheOneThatIsMeant() throws Exception {
        A11y a = new A11y();
        AccessibilityWindowInfo closing = a.app("App", page(APP));
        AccessibilityWindowInfo next = a.window(APPLICATION, "Next", new Rect(0, 0, 320, 470), page(NEXT));
        a.service.guardScreen(true);
        assertTrue(a.service.isListed(APP));
        assertEquals(APP, a.service.frontApp());
        assertEquals(APP, a.service.foregroundPackage());
        shadowOf(closing).setRoot(null);
        assertFalse(a.service.isListed(APP));
        assertEquals("the app under it comes up", NEXT, a.service.frontApp());
        assertEquals(NEXT, a.service.foregroundPackage());
        try {
            a.service.inputWindow(new JSONObject().put("window", new JSONObject().put("package", APP)), false);
            fail("found a window without content");
        } catch (BridgeException e) {
            assertEquals("window_not_found", e.code);
        }
        assertEquals(next.getId(), a.service.inputWindow(
                new JSONObject().put("window", new JSONObject().put("package", NEXT)), false).windowId);
    }
}
