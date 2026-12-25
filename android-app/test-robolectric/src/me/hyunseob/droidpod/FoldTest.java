package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.res.Configuration;
import android.widget.EditText;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

/** What folding, turning or resizing the phone's screen leaves as it is. */
@RunWith(RobolectricTestRunner.class)
public class FoldTest {
    private static final int SETTINGS = 1;

    @Before
    public void installedAndSetUp() {
        TestApp.reset();
        TestApp.prefs().edit().putBoolean(Prefs.KEY_SETUP_COMPLETED, true).commit();
    }

    private static String alert() {
        int id = ReflectionHelpers.getStaticField(BridgeService.class, "ALERT_NOTIFICATION_ID");
        Notification n = shadowOf(TestApp.app().getSystemService(NotificationManager.class)).getNotification(id);
        return n == null ? null : n.extras.getString(Notification.EXTRA_TEXT);
    }

    private static Configuration turned() {
        Configuration c = new Configuration(TestApp.app().getResources().getConfiguration());
        c.orientation = Configuration.ORIENTATION_LANDSCAPE;
        c.screenWidthDp = 800;
        c.smallestScreenWidthDp = 700;
        return c;
    }

    @Test
    public void anAlertTheOwnerSwipedAwayStaysAwayUntilTheLanguageChanges() {
        TestApp.allow(true, true, true, false);
        BridgeService bridge = TestApp.service();
        // Which onCreate does, that this service has not been through.
        bridge.onConfigurationChanged(TestApp.app().getResources().getConfiguration());
        BridgeService.refreshAlertNotification(TestApp.app());
        assertTrue(alert(), alert().startsWith("Set DroidPod battery usage"));
        NotificationManager nm = TestApp.app().getSystemService(NotificationManager.class);
        nm.cancelAll();

        bridge.onConfigurationChanged(turned());
        assertNull("a rotation", alert());
        assertNull("the status neither", shadowOf(nm).getNotification(1));

        RuntimeEnvironment.setQualifiers("+ko");
        bridge.onConfigurationChanged(TestApp.app().getResources().getConfiguration());
        assertEquals(TestApp.app().getString(R.string.alert_battery_body), alert());
        assertTrue(alert(), !alert().startsWith("Set DroidPod"));
    }

    @Test
    public void theAppKeepsItsDialogAndWhatIsTyped() {
        TestApp.allow(true, true, true, true);
        ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity app = c.get();
        ReflectionHelpers.callInstanceMethod(app, "selectTab", ClassParameter.from(int.class, SETTINGS));
        EditText url = ReflectionHelpers.getField(app, "webhookUrlInput");
        url.setText("https://typed.example/hook");
        ReflectionHelpers.callInstanceMethod(app, "confirmResetTailscale");
        AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();

        Configuration dark = turned();
        dark.uiMode ^= Configuration.UI_MODE_NIGHT_MASK;
        c.configurationChange(dark);
        assertSame("not rebuilt", app, c.get());
        assertTrue(dialog.isShowing());
        assertTrue(url.isShown());
        assertEquals("https://typed.example/hook", url.getText().toString());
        dialog.dismiss();

        // The sizes in it are those of the density it was built for.
        Configuration denser = new Configuration(dark);
        denser.densityDpi += 40;
        c.configurationChange(denser);
        assertNotSame("rebuilt", app, c.get());
        c.close();
    }
}
