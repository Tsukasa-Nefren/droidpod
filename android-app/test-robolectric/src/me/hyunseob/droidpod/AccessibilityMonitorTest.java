package me.hyunseob.droidpod;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.provider.Settings;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

/** A service that is switched off, and one that is on but that Android has not connected. */
@RunWith(RobolectricTestRunner.class)
public class AccessibilityMonitorTest {
    private Context ctx;
    private Bridge bridge;
    private String own;

    @Before public void setUp() {
        TestApp.reset();
        ctx = TestApp.app();
        TestApp.allow(true, false, true, true);
        TestApp.prefs().edit().putBoolean(Prefs.KEY_SETUP_COMPLETED, true).putBoolean(Prefs.KEY_ACCESSIBILITY_SEEN, true).commit();
        BridgeState.update(s -> s.serviceRunning = true);
        bridge = new Bridge(new Transcript());
        bridge.service.running = true;
        own = new ComponentName(ctx, PhoneAccessibilityService.class).flattenToString();
    }

    @After public void tearDown() {
        settings("");
    }

    private void settings(String entries) {
        Settings.Secure.putString(ctx.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, entries);
    }

    private NotificationManager notifications() {
        return ctx.getSystemService(NotificationManager.class);
    }

    private static int alertId() {
        return ReflectionHelpers.getStaticField(BridgeService.class, "ALERT_NOTIFICATION_ID");
    }

    private Notification alert() {
        return shadowOf(notifications()).getNotification(alertId());
    }

    private String title() {
        return alert() == null ? null : alert().extras.getString(Notification.EXTRA_TITLE);
    }

    private void syncs(int n) {
        for (int i = 0; i < n; i++) {
            bridge.service.sync();
            BridgeService.refreshAlertNotification(ctx);
        }
    }

    @Test @Config(sdk = {28, 35}) public void exactComponentAndStatusOnlyExposeOwnState() throws Exception {
        settings(own + "Other:broken:private.app/.Service");
        JSONObject status = bridge.dispatch("status", "{}");
        assertFalse(status.getBoolean("accessibility_configured"));
        assertEquals("accessibility_disabled", status.getJSONArray("issues").getJSONObject(0).getString("code"));
        JSONObject tree = bridge.dispatch("get_tree", "{}");
        assertTrue(tree.getString("error"), tree.getString("error").contains("not enabled"));
        assertFalse(tree.has("accessibility_configured"));

        settings("private.app/.Service:" + ComponentName.unflattenFromString(own).flattenToShortString());
        status = bridge.dispatch("status", "{}");
        assertTrue(status.getBoolean("accessibility_configured"));
        assertFalse(status.getBoolean("accessibility_enabled"));
        assertTrue(status.getBoolean("notification_listener_enabled"));
        assertEquals("accessibility_unbound", status.getJSONArray("issues").getJSONObject(0).getString("code"));
        assertFalse(status.toString().contains("private.app"));
        String report = Diagnostics.report(ctx, BridgeState.get());
        assertTrue(report, report.contains("Accessibility · Enabled in settings Yes · Connected No"));
        assertFalse(report.contains("private.app"));
        tree = bridge.dispatch("get_tree", "{}");
        assertEquals("accessibility_disabled", tree.getString("error_code"));
        assertTrue(tree.getString("error").contains("disconnected"));
        assertTrue(tree.getBoolean("accessibility_configured"));
    }

    @Test public void anUnreadableSettingIsNeitherOnNorOff() {
        Context closed = new ContextWrapper(ctx) {
            @Override public ContentResolver getContentResolver() {
                throw new SecurityException();
            }
        };
        assertNull(AccessibilityMonitor.configured(closed));
        assertFalse(AccessibilityMonitor.unbound(closed));
        BridgeException e = AccessibilityMonitor.disconnected(closed);
        assertEquals("accessibility_disabled", e.code);
        assertTrue(e.getMessage().contains("disconnected"));
        assertFalse(e.extra.has("accessibility_configured"));
    }

    @Test public void disconnectRecoversAndOldDestroyCannotClearNewService() throws Exception {
        settings(own);
        PhoneAccessibilityService old = new A11y().service;
        old.onServiceConnected();
        old.onInterrupt();
        syncs(3);
        assertNull(alert());
        assertTrue(bridge.dispatch("status", "{}").getBoolean("accessibility_enabled"));
        old.onUnbind(new Intent());
        assertNull(PhoneAccessibilityService.instance);
        syncs(1);
        assertNull("one sync can fall into an update", alert());
        syncs(1);
        assertEquals("Accessibility disconnected", title());
        PhoneAccessibilityService next = new A11y().service;
        next.onServiceConnected();
        assertNull(alert());
        old.onDestroy();
        syncs(3);
        assertNull(alert());
        assertSame(next, PhoneAccessibilityService.instance);
        assertFalse(bridge.dispatch("status", "{}").has("accessibility_configured"));
        String report = Diagnostics.report(ctx, BridgeState.get());
        assertTrue(report.contains("Accessibility connected"));
        assertTrue(report.contains("Accessibility unbound"));
        assertTrue(report.contains("Accessibility service destroyed"));
        assertTrue(report.contains("Last app exit · —"));
        next.onDestroy();
        syncs(2);
        assertEquals("Accessibility disconnected", title());
    }

    /** The owner turns the switch while the alert stands: its words follow, without a second sound. */
    @Test public void theAlertFollowsTheSwitchWithoutASecondOne() {
        settings("");
        syncs(2);
        assertEquals("Accessibility service is off", title());
        assertEquals("the first one is heard", 0, alert().flags & Notification.FLAG_ONLY_ALERT_ONCE);
        settings(own + ":other.app/.Service");
        BridgeService.refreshAlertNotification(ctx);
        assertEquals("Accessibility disconnected", title());
        assertNotEquals(0, alert().flags & Notification.FLAG_ONLY_ALERT_ONCE);
        assertEquals(1, notifications().getActiveNotifications().length);
    }

    @Test public void dismissalIsFinalForThisDisconnect() {
        settings(own);
        syncs(2);
        assertNotNull(alert());
        notifications().cancel(alertId());
        settings(own + ":other.app/.Service");
        syncs(5);
        assertNull(alert());
        settings("");
        syncs(5);
        assertNull("nor told again in other words", alert());
    }
}
