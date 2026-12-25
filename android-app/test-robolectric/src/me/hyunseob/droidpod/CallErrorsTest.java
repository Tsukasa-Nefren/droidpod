package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.view.accessibility.AccessibilityWindowInfo;
import java.io.InputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

/**
 * An error nobody has thought of, such as a phone without memory, at every place of a call. An Error that leaves the
 * call's thread ends DroidPod for all clients. An answer that is there already goes out as it is, and no input that
 * went out is ever told as not_sent.
 */
@RunWith(RobolectricTestRunner.class)
@Config(shadows = {SlowApps.Window.class, SlowApps.View.class, SlowApps.Service.class})
public class CallErrorsTest {
    private static final String APP = "com.example.app";

    /** Breaks where it is told to, from the first input on. */
    public static class Broken extends PhoneAccessibilityService {
        static volatile String at = "";
        static volatile boolean now;

        private static void broken(String here) {
            if (now && at.equals(here)) throw new OutOfMemoryError(here);
        }

        @Override public String sensitiveOnScreen() {
            broken("look");
            return super.sensitiveOnScreen();
        }

        @Override public List<AccessibilityWindowInfo> getWindows() {
            broken("windows");
            return super.getWindows();
        }

        @Override void inputEnds(AppWindows.Input input, JSONObject result) {
            broken("end");
            super.inputEnds(input, result);
        }

        @Override String appsAfter() {
            broken("apps");
            return super.appsAfter();
        }

        @Override void captureAfterFailure(JSONObject out, JSONObject p, Snapshot before) throws Exception {
            broken("failure");
            super.captureAfterFailure(out, p, before);
        }
    }

    private Bridge bridge;

    @Before
    public void freshInstall() {
        TestApp.reset();
        A11y.reset();
        SlowApps.reset();
        TestApp.prefs().edit().putBoolean(Prefs.KEY_SETUP_COMPLETED, true).commit();
        bridge = new Bridge(new Transcript());
        Broken.now = false;
        SlowApps.startClock();
    }

    @After
    public void clockStands() {
        SlowApps.stopClock();
    }

    private static void screen() {
        A11y a = new A11y(Broken.class);
        ReflectionHelpers.setStaticField(PhoneAccessibilityService.class, "instance", a.service);
        a.app("App", Node.of(APP, "android.widget.FrameLayout", 0, 0, 320, 470)
                .add(Node.of(APP, "android.widget.Button", 0, 100, 320, 150).text("Go").click()));
    }

    /** The answer tsfunnel gets. */
    private JSONObject rpc(BridgeService.Dispatcher d, String action, String params) throws Exception {
        String request = "{\"action\":\"" + action + "\",\"params\":" + params + ",\"lease_ttl_ms\":30000,\"caller_id\":\"c\"}";
        return new JSONObject(new String(bridge.service.handleRpc(d, request.getBytes(StandardCharsets.UTF_8)).body, StandardCharsets.UTF_8));
    }

    private JSONObject call(String action, String params) throws Exception {
        JSONObject answer = rpc(bridge.service.rpc::dispatch, action, params);
        assertTrue(answer.toString(), answer.getBoolean("ok"));
        assertFalse(ReflectionHelpers.<InputLocks>getStaticField(RpcDispatcher.class, "inputLocks").isBusy());
        JSONArray journal = ReflectionHelpers.callStaticMethod(RpcDispatcher.class, "journalJson",
                ClassParameter.from(String.class, "c"));
        assertFalse(journal.toString(), journal.toString().contains("in_flight"));
        return answer.getJSONObject("result");
    }

    @Test
    public void anInputThatWentOutStaysSentWhateverBreaksAfterIt() throws Exception {
        for (String at : new String[] {"look", "windows", "end", "apps", ""}) {
            screen();
            Broken.now = false;
            Broken.at = at;
            SlowApps.inputs();
            SlowApps.onInput(() -> Broken.now = true);
            JSONObject r = call("click", "{\"text\":\"Go\"}");
            assertEquals(at, 1, SlowApps.inputs());
            assertEquals(at + r, BridgeException.SENT, r.optString("outcome"));
            assertEquals(at + r, !"windows".equals(at), r.has("screen"));
            assertEquals(at + r, "windows".equals(at) ? "internal_error" : "", r.optString("screen_unread"));
        }
    }

    @Test
    public void aRefusalStaysWhatItIs() throws Exception {
        screen();
        Broken.at = "failure";
        Broken.now = true;
        JSONObject r = call("click", "{\"text\":\"Nowhere\"}");
        assertEquals(r.toString(), "no_match", r.getString("error_code"));
        assertEquals(r.toString(), BridgeException.NOT_SENT, r.getString("outcome"));
    }

    /** What an Error leaves open is not told as not_sent, and tsfunnel takes ok:false for that. */
    @Test
    public void anErrorOutOfACallIsAnAnswerToo() throws Exception {
        BridgeService.Dispatcher broken = (action, p, deadline, caller, ttl) -> {
            ScreenLayout.reads("320x470@0", false);
            throw new StackOverflowError();
        };
        JSONObject answer = rpc(broken, "click", "{\"text\":\"Go\"}"), r = answer.getJSONObject("result");
        assertTrue(answer.toString(), answer.getBoolean("ok"));
        assertFalse("nothing was shown", answer.has("layout"));
        assertEquals(BridgeException.UNKNOWN, r.getString("outcome"));
        assertEquals("internal_error", r.getString("error_code"));
        r = rpc(broken, "get_tree", "{}").getJSONObject("result");
        assertFalse("a read sends nothing " + r, r.has("outcome"));
        assertEquals("internal_error", r.getString("error_code"));
    }

    @Test
    public void anAnswerTooLargeForTheMemoryStillSaysWhatWasDone() throws Exception {
        Object huge = new Object() {
            @Override public String toString() {
                throw new OutOfMemoryError();
            }
        };
        JSONObject r = rpc((a, p, d, c, t) -> put(put(new JSONObject(), "outcome", "sent"), "screen", huge), "click", "{}").getJSONObject("result");
        assertEquals("{\"outcome\":\"sent\",\"screen_unread\":\"internal_error\"}", r.toString());
        r = rpc((a, p, d, c, t) -> put(new JSONObject(), "screen", huge), "get_tree", "{}").getJSONObject("result");
        assertEquals("internal_error", r.getString("error_code"));
    }

    /** The memory can also run out later, when the whole answer is sealed for tsfunnel. */
    @Test
    public void whatIsSentInsteadOfTheWholeAnswerSaysWhatWasDone() throws Exception {
        String tree = String.join("", java.util.Collections.nCopies(1000, "row "));
        LocalLink.Answer a = bridge.service.handleRpc((n, p, d, c, t) -> put(put(new JSONObject(), "outcome", "sent"), "screen", tree),
                "{\"action\":\"click\",\"params\":{}}".getBytes(StandardCharsets.UTF_8));
        assertTrue(new String(a.body, StandardCharsets.UTF_8).contains(tree));
        assertEquals("{\"ok\":true,\"result\":{\"outcome\":\"sent\",\"screen_unread\":\"internal_error\"}}",
                new String(a.brief.get(), StandardCharsets.UTF_8));
    }

    private static JSONObject put(JSONObject o, String key, Object value) {
        try {
            return o.put(key, value);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    @Test
    public void onlyARequestThatCannotBeReadIsRefused() throws Exception {
        BridgeService.Dispatcher never = (action, p, deadline, caller, ttl) -> {
            throw new AssertionError("nothing is to run");
        };
        StringBuilder deep = new StringBuilder();
        for (int i = 0; i < 200_000; i++) deep.append('[');
        for (String request : new String[] {"", "{\"action\":", "{\"script_epoch\":\"x\"}", "{\"action\":\"click\",\"params\":" + deep}) {
            JSONObject answer = new JSONObject(new String(bridge.service.handleRpc(never, request.getBytes(StandardCharsets.UTF_8)).body, StandardCharsets.UTF_8));
            assertFalse(answer.getBoolean("ok"));
            assertEquals("bad_request", answer.getString("error_code"));
        }
    }

    /** An Error on the thread that listens would end DroidPod just the same. */
    @Test
    public void theListenerSurvivesACallThatGetsNoThread() {
        ReflectionHelpers.setField(bridge.service, "rpcPool", new java.util.concurrent.ThreadPoolExecutor(0, 1, 1,
                java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.SynchronousQueue<>()) {
            @Override public void execute(Runnable call) {
                throw new OutOfMemoryError("pthread_create failed");
            }
        });
        boolean[] closed = {false};
        bridge.service.accepted(new Socket() {
            @Override public synchronized void close() {
                closed[0] = true;
            }
        });
        assertTrue(closed[0]);
    }

    @Test
    public void theThreadOfACallSurvivesAnError() {
        boolean[] closed = {false};
        Socket broken = new Socket() {
            @Override public void setSoTimeout(int ms) {}

            @Override public InputStream getInputStream() {
                throw new OutOfMemoryError();
            }

            @Override public synchronized void close() {
                closed[0] = true;
            }
        };
        ReflectionHelpers.callInstanceMethod(bridge.service, "handleLocalHttp", ClassParameter.from(Socket.class, broken));
        assertTrue(closed[0]);
    }
}
