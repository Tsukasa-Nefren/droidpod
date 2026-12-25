package me.hyunseob.droidpod;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.IpPrefix;
import android.net.LinkProperties;
import android.net.NetworkCapabilities;
import android.net.RouteInfo;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import java.net.InetAddress;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowNetworkCapabilities;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
public class DiagnosticsTest {
    private Context ctx;
    private static final String STATUS = "{\"clients\":[{\"client_id\":\"secret-id\",\"client_name\":\"Private\"}],"
            + "\"tailscale\":{\"backend_state\":\"Running\",\"online\":true,\"relay\":\"Private\"},"
            + "\"transport\":{\"accepted_at\":1000,\"ok\":3,\"ok_at\":2000,\"failed\":2,\"failed_at\":3000,"
            + "\"timeouts\":1,\"http_at\":4000,\"mcp_at\":5000,\"extra\":\"Private\"}}";

    @Before public void running() {
        TestApp.reset();
        ctx = TestApp.app();
        TestApp.allow(true, true, true, true);
        TestApp.prefs().edit().putBoolean(Prefs.KEY_SETUP_COMPLETED, true).putString(Prefs.KEY_HOSTNAME, "Private")
                .putString(Prefs.KEY_WEBHOOK_URL, "https://private.invalid/secret").commit();
        BridgeState.update(s -> {
            s.childStartedAt = 100;
            s.childFunnel = s.serviceRunning = s.rpcListening = s.funnelReady = true;
            s.mcpUrl = "https://private.invalid/mcp";
            s.lastStatus = "Private 123456 tskey-secret";
            s.certError = "Private 192.0.2.1";
        });
    }

    private String report() {
        String r = Diagnostics.report(ctx, BridgeState.get());
        for (String forbidden : new String[]{"Private", "private.invalid", "secret", "123456", "https:", "192.0.2.1"})
            assertFalse(r, r.contains(forbidden));
        return r;
    }

    /** The phone's network as an app sees it: what carries it, and the ways that lead out. */
    private void network(int transport, String... ways) throws Exception {
        ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        NetworkCapabilities caps = ShadowNetworkCapabilities.newInstance();
        shadowOf(caps).addTransportType(transport);
        shadowOf(cm).setNetworkCapabilities(cm.getActiveNetwork(), caps);
        LinkProperties lp = new LinkProperties();
        for (String way : ways) {
            String[] w = way.split("/");
            ReflectionHelpers.callInstanceMethod(lp, "addRoute", ReflectionHelpers.ClassParameter.from(RouteInfo.class,
                    ReflectionHelpers.callConstructor(RouteInfo.class, ReflectionHelpers.ClassParameter.from(IpPrefix.class,
                            ReflectionHelpers.callConstructor(IpPrefix.class, ReflectionHelpers.ClassParameter.from(InetAddress.class,
                                    InetAddress.getByName(w[0])), ReflectionHelpers.ClassParameter.from(int.class, Integer.parseInt(w[1])))))));
        }
        shadowOf(cm).setLinkProperties(cm.getActiveNetwork(), lp);
    }

    @Test public void saysWhenAllOfTheInternetGoesThroughAVpn() throws Exception {
        String line = "All internet through a VPN app, such as a Tailscale exit node ";
        network(NetworkCapabilities.TRANSPORT_WIFI, "0.0.0.0/0");
        assertTrue(report().contains(line + "No"));
        network(NetworkCapabilities.TRANSPORT_VPN, "100.64.0.0/10");
        assertTrue("only its own addresses", report().contains(line + "No"));
        RpcDispatcher rpc = new RpcDispatcher(ctx);
        assertFalse(rpc.dispatch("status", new JSONObject(), Long.MAX_VALUE, "test", 0).has("vpn"));
        network(NetworkCapabilities.TRANSPORT_VPN, "100.64.0.0/10", "0.0.0.0/0");
        assertTrue(report().contains(line + "Yes"));
        assertTrue(rpc.dispatch("status", new JSONObject(), Long.MAX_VALUE, "test", 0).getString("vpn").contains("exit node"));
    }

    @Test public void lastSampleSurvivesControlFailureExitAndNewLaunch() throws Exception {
        TestApp.prefs().edit().putString(Prefs.KEY_UPDATE_FROM, "0.8.1").commit();
        Diagnostics.appStarted(ctx);
        Diagnostics.event(ctx, "READY Funnel listening on https://private.invalid/mcp");
        Diagnostics.event(ctx, "CERT_ERROR=Private 192.0.2.1");
        try (FakeTsfunnel server = new FakeTsfunnel().status(STATUS)) {
            ControlClient.syncControl(ctx);
            String live = report();
            assertTrue(live, live.contains("TLS successes 3") && live.contains("TLS failures 2"));
            assertTrue(live.contains("Last MCP request 1970-01-01 00:00:05"));
            assertTrue(live.contains("Updated from · 0.8.1"));
            assertTrue(live.contains("Tailscale · Online"));
            server.status("{}");
            ControlClient.syncControl(ctx);
            assertTrue(report().contains("Saved sample"));
            assertTrue(report().contains("TLS successes 3"));
        }
        ControlClient.syncControl(ctx);
        assertTrue(report().contains("Could not connect"));
        assertTrue(report().contains("Saved sample"));
        Diagnostics.record(ctx, Diagnostics.Event.CHILD_ERROR);
        BridgeState.update(s -> { s.childStartedAt = 0; s.funnelReady = false; });
        assertTrue(report().contains("nonzero"));
        TestApp.reset();
        Diagnostics.appStarted(ctx);
        assertTrue(report().contains("TLS failures 2"));
        assertTrue(report().contains("Saved sample"));
        assertTrue(report().contains("Listener ready ·"));
    }

    @Test public void unchangedTrafficKeepsLatestObservationAfterDisconnectAndRestart() throws Exception {
        JSONObject status = new JSONObject(STATUS);
        assertTrue(Diagnostics.sample(ctx, BridgeState.get(), status.getJSONObject("transport"),
                status.getJSONObject("tailscale"), 1000L));
        assertTrue(report().contains("Public Funnel · 1970-01-01 00:00:01"));
        try (FakeTsfunnel server = new FakeTsfunnel().status(STATUS)) {
            ControlClient.syncControl(ctx);
        }
        long last = BridgeState.get().controlOkAt;
        assertTrue(last > 1000);
        ControlClient.syncControl(ctx);
        assertTrue(report().contains("Saved sample"));
        TestApp.reset();
        assertEquals(last, ctx.getSharedPreferences("connection_history", Context.MODE_PRIVATE).getLong("sample", 0));
        assertFalse(report().contains("Public Funnel · 1970-01-01 00:00:01"));
        assertTrue(report().contains("TLS successes 3"));
    }

    @Test public void onlineRequiresARunningBackendAndValidKey() throws Exception {
        try (FakeTsfunnel server = new FakeTsfunnel()) {
            for (String[] pair : new String[][]{{"Starting", "Starting…"}, {"Stopped", "Stopped"},
                    {"NeedsLogin", "Sign-in required"}, {"Private", "Unknown"}, {"Running", "Online"}}) {
                server.status(STATUS.replace("Running", pair[0]));
                ControlClient.syncControl(ctx);
                assertTrue(report().contains("Tailscale · " + pair[1]));
            }
            server.status(STATUS.replace("\"online\":true", "\"online\":true,\"key_expired\":true"));
            ControlClient.syncControl(ctx);
            assertTrue(report().contains("Tailscale · Key expired"));
        }
    }

    @Test public void historyIsBoundedAndRevalidatesPersistedStrings() {
        for (int i = 0; i < 30; i++) Diagnostics.record(ctx, Diagnostics.Event.APP);
        assertEquals(24, report().split("App started", -1).length - 1);
        SharedPreferences p = ctx.getSharedPreferences("connection_history", Context.MODE_PRIVATE);
        p.edit().putString("event1", "Private").putString("version0", "https://private.invalid")
                .putLong("check_run", 100).putString("check", "Private").commit();
        assertTrue(report().contains("Check unavailable"));
    }

    @Test public void slowCallsAreListedWithWhatTookTheTime() {
        assertFalse(report().contains("Slow calls"));
        Diagnostics.called(ctx, "click", new long[] {4999, 1, 1, 1});
        Diagnostics.called(ctx, "wait", new long[] {9000, 1, 1, 1});
        Diagnostics.called(ctx, "Private 1", new long[] {9000, 1, 1, 1});
        String none = report();
        assertFalse(none, none.contains("Slow calls") || none.contains("4999 ms") || none.contains("9000 ms"));
        for (int i = 0; i < 10; i++) Diagnostics.called(ctx, "scroll", new long[] {7000 + i, 5100, 90, 1800});
        String r = report();
        assertTrue(r, r.contains("scroll · 7009 ms · waiting for apps 5100 ms (longest answer 90 ms) · screen coming to rest 1800 ms"));
        assertTrue(r, r.indexOf("7009 ms") < r.indexOf("7002 ms"));
        assertFalse(r, r.contains("7001 ms"));
        ctx.getSharedPreferences("connection_history", Context.MODE_PRIVATE).edit().putString("slow1", "1 Private 1 1 1 1")
                .putString("slow3", "https://private.invalid").commit();
        r = report();
        assertTrue("the newest is the damaged one: " + r, r.contains("Slow calls") && r.contains("7008 ms") && !r.contains("7009 ms"));
    }

    @Test public void checkOnlyRunsForCurrentPublicListener() throws Exception {
        try (FakeTsfunnel server = new FakeTsfunnel().answer("/control/funnel-check", 200,
                "{\"result\":\"tls\",\"elapsed_ms\":4200,\"body\":\"Private\"}")) {
            Diagnostics.check(ctx, 99);
            TestApp.prefs().edit().putString(Prefs.KEY_NETWORK_MODE, Prefs.MODE_TAILNET).commit();
            Diagnostics.check(ctx, 100);
            TestApp.prefs().edit().putString(Prefs.KEY_NETWORK_MODE, Prefs.MODE_FUNNEL).commit();
            BridgeState.update(s -> s.childFunnel = false);
            Diagnostics.check(ctx, 100);
            assertEquals("", server.takeRequests());
            BridgeState.update(s -> s.childFunnel = true);
            Diagnostics.check(ctx, 100);
            assertEquals("  sent to tsfunnel: POST /control/funnel-check {}\n", server.takeRequests());
            assertTrue(report().contains("TLS handshake failed · 4200 ms"));
            BridgeState.update(s -> s.childStartedAt = 200);
            assertFalse(report().contains("4200 ms"));
        }
    }

    @Test @Config(sdk = {28, 35}) public void checkAndCopyRequireTapsAndClipboardIsProtected() throws Exception {
        ClipboardManager clipboard = ctx.getSystemService(ClipboardManager.class);
        try (FakeTsfunnel server = new FakeTsfunnel().status(STATUS)
                .answer("/control/funnel-check", 200, "{\"result\":\"ok\",\"elapsed_ms\":240,\"connected_ms\":50,\"secure_ms\":230}")) {
            Transcript log = new Transcript();
            Screen screen = Screen.launch(log).tap("Settings").tap("Connection diagnostics");
            ViewGroup box = log.dialog().findViewById(R.id.connection_diagnostics);
            assertFalse(server.takeRequests().contains("funnel-check"));
            assertFalse(clipboard.hasPrimaryClip());
            assertTrue(box.getChildAt(1).performClick());
            TestApp.settle();
            screen.refresh();
            assertTrue(server.takeRequests().contains("POST /control/funnel-check {}"));
            assertFalse(clipboard.hasPrimaryClip());
            assertTrue(box.getChildAt(2).performClick());
            String copied = clipboard.getPrimaryClip().getItemAt(0).getText().toString();
            assertEquals(((TextView) box.getChildAt(3)).getText().toString(), copied);
            assertTrue(copied, copied.contains("HTTPS responded on this phone"));
            assertTrue(copied.contains("TCP 50 ms · TLS 230 ms"));
            assertFalse(copied.contains("Private"));
            try {
                ClipboardActivity.readFocused(ctx);
                fail("MCP read the diagnostics clip");
            } catch (BridgeException expected) {
                assertEquals("clipboard_protected", expected.code);
            }
            screen.confirmDialog();
        }
    }

    @Test public void tailnetOffersNoPublicCheck() {
        TestApp.prefs().edit().putString(Prefs.KEY_NETWORK_MODE, Prefs.MODE_TAILNET).commit();
        Transcript log = new Transcript();
        Screen screen = Screen.launch(log).tap("Settings").tap("Connection diagnostics");
        ViewGroup box = log.dialog().findViewById(R.id.connection_diagnostics);
        assertEquals(View.GONE, box.getChildAt(1).getVisibility());
        screen.confirmDialog();
    }
}
