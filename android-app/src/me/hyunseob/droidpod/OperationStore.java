package me.hyunseob.droidpod;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.HashMap;
import java.util.Map;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Keeps what became of replies and pressed buttons, so that a retry after
 * DroidPod was killed or updated does not send a second time. On disk are
 * hashes and {@link #brief} only: no message, title, conversation, button or key.
 */
final class OperationStore implements OperationLog.Store {
    private static final String[] KEPT = {"outcome", "error_code", "action", "package", "app_acknowledged",
            "ack_signal", "dismissed", "reply_shown"};

    private final Context ctx;

    OperationStore(Context ctx) {
        this.ctx = ctx.getApplicationContext();
    }

    static String brief(JSONObject result) throws JSONException {
        return new JSONObject(result, KEPT).toString();
    }

    private SharedPreferences prefs() {
        return ctx.getSharedPreferences("operations", Context.MODE_PRIVATE);
    }

    @Override
    public Map<String, String> load() {
        Map<String, String> out = new HashMap<>();
        for (Map.Entry<String, ?> e : prefs().getAll().entrySet()) {
            if (e.getValue() instanceof String) out.put(e.getKey(), (String) e.getValue());
        }
        return out;
    }

    @Override
    public void save(String key, String value, boolean now) {
        SharedPreferences.Editor edit = value == null ? prefs().edit().remove(key) : prefs().edit().putString(key, value);
        if (now) edit.commit();
        else edit.apply();
    }
}
