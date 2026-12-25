package me.hyunseob.droidpod;

/**
 * Which condition, if any, is worth a heads-up notification: one that can
 * cut DroidPod off while the app is not open on screen. The most pressing
 * one wins. Nothing here touches Android; the service posts the result.
 */
final class Alerts {
    /** An update, a restart or a tool that suspends the service for a moment can fall into one sync, not into two. */
    private static final int MISSED_SYNCS = 2;

    private Alerts() {
    }

    static final class Alert {
        /** Names the condition and its detail: the same key means the same alert is already showing. */
        final String key;
        final String title;
        final String body;

        private Alert(String key, String title, String body) {
            this.key = key;
            this.title = title;
            this.body = body;
        }
    }

    /**
     * @param setupDone whether the user has finished setup once
     * @param batteryOk whether DroidPod is exempt from battery optimization
     * @param accessUnbound whether the accessibility service is switched on but not connected
     * @param nowSeconds the wall clock, in seconds since the epoch
     * @return the alert to show, or null when nothing needs one
     */
    static Alert pick(BridgeState st, boolean setupDone, boolean batteryOk, long nowSeconds) {
        return pick(st, setupDone, batteryOk, false, nowSeconds, UiStrings.english());
    }

    static Alert pick(BridgeState st, boolean setupDone, boolean batteryOk, boolean accessUnbound, long nowSeconds,
            UiStrings s) {
        UiStrings text = s != null ? s : UiStrings.english();
        if (st.tsKeyExpired) {
            return new Alert("key_expired", text.get(UiStrings.Key.ALERT_KEY_EXPIRED_TITLE),
                    text.get(UiStrings.Key.ALERT_KEY_EXPIRED_BODY));
        }
        if (setupDone && !st.funnelReady && !st.authUrl.isEmpty()) {
            return new Alert("needs_login:" + st.authUrl, text.get(UiStrings.Key.ALERT_NEEDS_LOGIN_TITLE),
                    text.get(UiStrings.Key.ALERT_NEEDS_LOGIN_BODY));
        }
        if (setupDone && st.accessibilityMissed >= MISSED_SYNCS) {
            // One key for both: it is one loss, whichever way out of it there is.
            return new Alert("accessibility_lost",
                    text.get(accessUnbound ? UiStrings.Key.ACCESSIBILITY_UNBOUND_TITLE : UiStrings.Key.ALERT_ACCESSIBILITY_TITLE),
                    text.get(accessUnbound ? UiStrings.Key.ALERT_ACCESSIBILITY_UNBOUND_BODY : UiStrings.Key.ALERT_ACCESSIBILITY_BODY));
        }
        if (setupDone && !batteryOk) {
            return new Alert("battery_opt", text.get(UiStrings.Key.ALERT_BATTERY_TITLE),
                    text.get(UiStrings.Key.ALERT_BATTERY_BODY));
        }
        if (st.tsKeyExpiringSoon && st.tsKeyExpiryAt > 0L) {
            int days = daysUntilKeyExpiry(st.tsKeyExpiryAt, nowSeconds);
            String body = days <= 1
                    ? text.get(UiStrings.Key.ALERT_KEY_EXPIRING_24H)
                    : text.plural(UiStrings.PluralKey.ALERT_KEY_EXPIRING_DAYS, days, days);
            return new Alert("key_expiring:" + days, text.get(UiStrings.Key.ALERT_KEY_EXPIRING_TITLE), body);
        }
        if (!st.recentBackgroundKillNotice.isEmpty()) {
            return new Alert("bg_kill:" + st.recentBackgroundKillNotice,
                    text.get(UiStrings.Key.ALERT_BG_KILL_TITLE),
                    UiStrings.bgKillNotice(st.recentBackgroundKillNotice, text));
        }
        return null;
    }

    /**
     * Whole days remaining before the Tailscale node key expires, or -1 if expiry is disabled.
     *
     * @param expiryAt when the key expires, in seconds since the epoch; 0 or less when it does not
     */
    static int daysUntilKeyExpiry(long expiryAt, long nowSeconds) {
        if (expiryAt <= 0L) return -1;
        long remainSec = expiryAt - nowSeconds;
        if (remainSec <= 0L) return 0;
        return (int) Math.max(1L, (remainSec + 86399L) / 86400L);
    }
}
