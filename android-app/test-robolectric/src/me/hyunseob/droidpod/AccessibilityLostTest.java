package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.robolectric.Shadows.shadowOf;

import android.app.Notification;
import android.app.NotificationManager;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.util.ReflectionHelpers;

/** The alert for an accessibility service that went away, and what must not raise it. */
@RunWith(RobolectricTestRunner.class)
public class AccessibilityLostTest {
    private BridgeService bridge;

    @Before
    public void setUp() {
        TestApp.reset();
        TestApp.prefs().edit().putBoolean(Prefs.KEY_SETUP_COMPLETED, true).commit();
        TestApp.allow(true, false, true, true);
        bridge = TestApp.service();
        bridge.running = true;
    }

    /** Android connects the service, as it does after the switch in the settings, an update and a restart. */
    private static PhoneAccessibilityService connect() {
        PhoneAccessibilityService ax = Robolectric.buildService(PhoneAccessibilityService.class).get();
        BridgeState.update(e -> e.serviceRunning = true);
        ax.onServiceConnected();
        return ax;
    }

    private static String alert() {
        int id = ReflectionHelpers.getStaticField(BridgeService.class, "ALERT_NOTIFICATION_ID");
        Notification n = shadowOf(TestApp.app().getSystemService(NotificationManager.class)).getNotification(id);
        return n == null ? null : n.extras.getString(Notification.EXTRA_TITLE);
    }

    @Test
    public void aLossIsToldAfterTwoSyncsAndTakenBack() {
        PhoneAccessibilityService ax = connect();
        bridge.sync();
        assertNull(alert());

        ax.onDestroy();
        bridge.sync();
        // Whatever else refreshes the alert says nothing about how long the service is gone.
        for (int i = 0; i < 5; i++) BridgeService.refreshAlertNotification(TestApp.app());
        ControlClient.syncControl(TestApp.app());
        assertNull("one sync can fall into an update", alert());

        bridge.sync();
        assertEquals("Accessibility service is off", alert());

        connect();
        assertNull("back at once, not with the next sync", alert());
    }

    @Test
    public void twoShortGapsAreNoLoss() {
        PhoneAccessibilityService ax = connect();
        for (int i = 0; i < 3; i++) {
            ax.onDestroy();
            bridge.sync();
            ax = connect();
        }
        ax.onDestroy();
        bridge.sync();
        assertNull(alert());
    }

    @Test
    public void aServiceThatWasNeverOnIsNotMissed() {
        for (int i = 0; i < 4; i++) bridge.sync();
        assertNull(alert());
    }

    @Test
    public void nobodyIsRemindedOfWhatTheyLeftOffOnPurpose() {
        TestApp.prefs().edit().putBoolean(Prefs.KEY_SETUP_COMPLETED, false).commit();
        connect().onDestroy();
        BridgeState.update(e -> {
            e.funnelReady = true;
            e.mcpUrl = "https://droidpod.example/mcp";
        });
        Screen.launch(new Transcript()).tap("Continue without all permissions →");
        for (int i = 0; i < 4; i++) bridge.sync();
        assertNull(alert());
    }

    /** The same, when it was off for a while before the owner went on without it. */
    @Test
    public void norOfWhatWasOffForLongBeforeThat() {
        TestApp.prefs().edit().putBoolean(Prefs.KEY_SETUP_COMPLETED, false).commit();
        connect().onDestroy();
        for (int i = 0; i < 3; i++) bridge.sync();
        BridgeState.update(e -> {
            e.funnelReady = true;
            e.mcpUrl = "https://droidpod.example/mcp";
        });
        Screen.launch(new Transcript()).tap("Continue without all permissions →");
        // Any screen of the app, a change of the battery saver, or tsfunnel refreshes the alert.
        BridgeService.refreshAlertNotification(TestApp.app());
        assertNull(alert());
    }

    /** Android keeps an app's notifications when it ends the process, and a new one has forgotten the alert. */
    @Test
    public void anAlertOfTheProcessBeforeGoesWhenTheServiceIsBack() {
        connect().onDestroy();
        bridge.sync();
        bridge.sync();
        assertEquals("Accessibility service is off", alert());

        ReflectionHelpers.setStaticField(BridgeService.class, "lastAlertKey", null);
        BridgeState.update(e -> e.accessibilityMissed = 0);
        connect();
        BridgeService.refreshAlertNotification(TestApp.app());
        assertNull(alert());
    }
}
