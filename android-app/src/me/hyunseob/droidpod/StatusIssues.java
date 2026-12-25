package me.hyunseob.droidpod;

import java.util.ArrayList;
import java.util.List;

/**
 * What phone_status lists under issues: each permission or setup check that
 * needs the user, with what they have to do about it. Nothing here touches
 * Android; the service asks Android for the flags.
 */
final class StatusIssues {
    private StatusIssues() {
    }

    static final class Issue {
        final String code;
        final String userAction;

        private Issue(String code, String userAction) {
            this.code = code;
            this.userAction = userAction;
        }
    }

    /**
     * @param accessibilityConfigured whether the owner's switch is on, null when that could not be read
     * @param nowSeconds the wall clock, in seconds since the epoch
     */
    static List<Issue> collect(
            BridgeState st,
            boolean accessibilityEnabled,
            Boolean accessibilityConfigured,
            boolean notifListenerEnabled,
            boolean notifListenerGranted,
            boolean batteryOptIgnored,
            boolean postNotifsGranted,
            long nowSeconds) {
        List<Issue> issues = new ArrayList<>();
        if (!accessibilityEnabled && Boolean.TRUE.equals(accessibilityConfigured)) {
            issues.add(new Issue("accessibility_unbound",
                    Edition.NAME + " is enabled in Accessibility, but Android has not connected it. Right after an update or a restart this can take a moment. If it stays disconnected, ask the owner to turn " + Edition.NAME + " off and on again under Settings > Accessibility (Samsung: > Installed apps), or to restart the phone."));
        } else if (!accessibilityEnabled && accessibilityConfigured == null) {
            issues.add(new Issue("accessibility_unavailable",
                    Edition.NAME + " is disconnected and could not read its Accessibility setting. Ask the owner to check it on the phone."));
        } else if (!accessibilityEnabled) {
            issues.add(new Issue("accessibility_disabled",
                    "Enable " + Edition.NAME + " under Settings > Accessibility (Samsung: > Installed apps). If Android 13+ refuses with \"Restricted setting\", open App info > menu > Allow restricted settings, then enable it again."));
        }
        if (!notifListenerEnabled && notifListenerGranted) {
            issues.add(new Issue("notification_listener_unbound",
                    "Notification access is granted for " + Edition.NAME + ", but Android has not connected the listener. Right after an update this can take a moment. If it stays, turn Notification access for " + Edition.NAME + " off and on again: the " + Edition.NAME + " app opens that page under Settings > System checks."));
        } else if (!notifListenerEnabled) {
            issues.add(new Issue("notification_listener_disabled",
                    "Enable Notification access for " + Edition.NAME + ": the " + Edition.NAME + " app opens that page under Settings > System checks."));
        }
        if (!batteryOptIgnored) {
            issues.add(new Issue("battery_optimization_active",
                    "Set " + Edition.NAME + " battery usage to Unrestricted under Settings > Apps > " + Edition.NAME + " > Battery so Android does not stop it in the background."));
        }
        if (st.tsKeyExpired) {
            issues.add(new Issue("tailscale_key_expired",
                    "The Tailscale node key expired. Open " + Edition.NAME + " to sign in again and disable key expiry in the Tailscale admin console."));
        } else if (st.tsKeyExpiringSoon && st.tsKeyExpiryAt > 0L) {
            int days = Alerts.daysUntilKeyExpiry(st.tsKeyExpiryAt, nowSeconds);
            issues.add(new Issue("tailscale_key_expiring_soon",
                    "Tailscale node key expires in " + days + " day(s). Disable key expiry for this device in the Tailscale admin console."));
        }
        if (!st.recentBackgroundKillNotice.isEmpty()) {
            issues.add(new Issue("background_kill_detected", st.recentBackgroundKillNotice));
        }
        if (!postNotifsGranted) {
            issues.add(new Issue("post_notifications_denied",
                    "Allow notifications for " + Edition.NAME + " under Settings > Apps > " + Edition.NAME + " > Notifications so the foreground service status stays visible."));
        }
        if (!st.setupError.isEmpty()) {
            issues.add(new Issue("tailscale_setup_incomplete",
                    "Finish Tailscale setup in the " + Edition.NAME + " app: " + st.setupError));
        }
        return issues;
    }
}
