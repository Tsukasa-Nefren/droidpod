package me.hyunseob.droidpod;

import android.content.ComponentName;
import android.content.Context;
import android.provider.Settings;
import android.text.TextUtils;

/** Tells an accessibility service the owner switched off from one that is on but that Android has not connected. */
final class AccessibilityMonitor {
    private AccessibilityMonitor() {
    }

    /**
     * Whether the owner's switch for this very service is on, or null when the setting cannot be read. The list
     * names other apps' services too; only the answer about this one leaves this method.
     */
    static Boolean configured(Context ctx) {
        try {
            String list = Settings.Secure.getString(ctx.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (TextUtils.isEmpty(list)) return false;
            ComponentName own = new ComponentName(ctx, PhoneAccessibilityService.class);
            for (String entry : list.split(":")) {
                if (own.equals(ComponentName.unflattenFromString(entry))) return true;
            }
            return false;
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    /** Switched on, but not connected. */
    static boolean unbound(Context ctx) {
        return PhoneAccessibilityService.instance == null && Boolean.TRUE.equals(configured(ctx));
    }

    /** The same code for both, so that clients keep knowing it; phone_status gives the way out of either. */
    static BridgeException disconnected(Context ctx) {
        Boolean configured = configured(ctx);
        if (Boolean.FALSE.equals(configured)) {
            return BridgeException.notSent("accessibility_disabled",
                    "The " + Edition.NAME + " accessibility service is not enabled on the phone.");
        }
        BridgeException e = BridgeException.notSent("accessibility_disabled",
                "The " + Edition.NAME + " accessibility service is disconnected. Check phone_status for recovery steps.");
        return configured == null ? e : e.put("accessibility_configured", true);
    }
}
