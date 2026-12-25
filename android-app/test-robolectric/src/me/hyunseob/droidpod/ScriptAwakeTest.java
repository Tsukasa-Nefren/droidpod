package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.content.ContextWrapper;
import android.os.Looper;
import android.os.PowerManager;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.shadows.ShadowPowerManager;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

/** The phone calls of a script keep the processor awake for a while; those of a client do not. */
@RunWith(RobolectricTestRunner.class)
public class ScriptAwakeTest {
    private BridgeService service;

    @Before
    public void freshInstall() {
        TestApp.reset();
        ShadowPowerManager.clearWakeLocks();
        service = TestApp.service();
    }

    @After
    public void clear() {
        ShadowPowerManager.clearWakeLocks();
    }

    /** One RPC as tsfunnel sends it, with a budget of 5 s. */
    private JSONObject rpc(String more) throws Exception {
        try (ServerSocket server = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))) {
            Thread accept = new Thread(() -> {
                while (!server.isClosed()) {
                    try {
                        ReflectionHelpers.callInstanceMethod(service, "handleLocalHttp",
                                ClassParameter.from(Socket.class, server.accept()));
                    } catch (IOException e) {
                        // Closed.
                    }
                }
            });
            accept.setDaemon(true);
            accept.start();
            LocalLink.Answer a = new LocalLink(TestApp.linkSecret()).call("http://127.0.0.1:" + server.getLocalPort(), "POST", "/rpc",
                    ("{\"action\":\"get_notifications\",\"deadline_ms\":5000" + more + "}").getBytes(StandardCharsets.UTF_8),
                    1500, 5000);
            return new JSONObject(new String(a.body, StandardCharsets.UTF_8));
        }
    }

    private static boolean held() {
        PowerManager.WakeLock lock = ShadowPowerManager.getLatestWakeLock();
        return lock != null && lock.isHeld();
    }

    private static void pass(long seconds) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds));
    }

    @Test
    public void aScriptStaysAwakeBetweenItsCallsAndNoLonger() throws Exception {
        rpc("");
        assertNull("a call of a client", ShadowPowerManager.getLatestWakeLock());

        assertTrue(rpc(",\"script_epoch\":0").getBoolean("ok"));
        assertTrue(held());
        assertEquals("DroidPod:Script", shadowOf(ShadowPowerManager.getLatestWakeLock()).getTag());
        pass(14);
        assertTrue("sleep() between two calls", held());
        rpc(",\"script_epoch\":0");
        pass(14);
        assertTrue("renewed by the next call", held());
        pass(2);
        assertFalse("the script has ended", held());
    }

    @Test
    public void aScriptFromBeforeAPauseHoldsNothing() throws Exception {
        InputPauseGuard.setPaused(TestApp.app(), true);
        InputPauseGuard.setPaused(TestApp.app(), false);
        assertEquals("paused", rpc(",\"script_epoch\":0").getJSONObject("result").getString("error_code"));
        assertNull(ShadowPowerManager.getLatestWakeLock());
    }

    @Test
    public void aShortCallDoesNotEndTheHoldOfALongOne() {
        ScriptAwake awake = new ScriptAwake(TestApp.app());
        awake.hold(45_000);
        awake.hold(1000);
        pass(54);
        assertTrue(held());
        pass(2);
        assertFalse(held());
    }

    @Test
    public void aRefusedLockIsNoError() {
        new ScriptAwake(new ContextWrapper(TestApp.app()) {
            @Override
            public Object getSystemService(String name) {
                if (Context.POWER_SERVICE.equals(name)) throw new SecurityException("no");
                return super.getSystemService(name);
            }
        }).hold(1000);
        assertNull(ShadowPowerManager.getLatestWakeLock());
    }
}
