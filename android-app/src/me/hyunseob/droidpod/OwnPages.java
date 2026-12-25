package me.hyunseob.droidpod;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Resources;
import android.net.Uri;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * DroidPod's own web pages in a browser on this phone. The owner approves clients and scripts there, so
 * they are no more an agent's to operate than DroidPod's own screen. All there is to go by is the
 * address field of the browsers known here: one that is scrolled away, or another browser's, goes
 * unseen. So this is a second layer, and the advice never to sign in on this phone stays.
 */
final class OwnPages {
    private OwnPages() {
    }

    /** Chrome and its relatives, Samsung Internet, Firefox, Android's WebView shell. */
    private static final String[] ADDRESS_FIELDS = {
            "url_bar", "location_bar_edit_text", "mozac_browser_toolbar_url_view", "url_field"};

    /** Whether w, a window of app pkg, is a browser at ownUrl, DroidPod's address. */
    static boolean shownIn(Context ctx, AccessibilityWindowInfo w, String pkg, String ownUrl) {
        if (ownUrl.isEmpty() || w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) return false;
        String[] fields = fieldsOf(ctx, pkg);
        if (fields.length == 0) return false;
        try {
            AccessibilityNodeInfo root = Ask.root(w);
            if (root == null) return false;
            for (String id : fields) {
                for (AccessibilityNodeInfo field : Ask.byViewId(root, pkg + ":id/" + id)) {
                    CharSequence text = field.getText();
                    // Browsers may put marks for the writing direction around an address.
                    if (text != null && SafeUrls.isOwnHost(text.toString().replaceAll("\\p{Cf}", ""), ownUrl)) return true;
                }
            }
        } catch (RuntimeException ignored) {
            // The window went away meanwhile.
        }
        return false;
    }

    /** Which of the fields an app can have, by its name and the time of its last update. */
    private static final Map<String, String[]> FIELDS = new ConcurrentHashMap<>();

    /**
     * Android finds a view by the number that the app's resources give its name, so an app without that name has no
     * such view. It need not be asked, and what it is busy with is nothing to an input beside it.
     */
    private static String[] fieldsOf(Context ctx, String pkg) {
        if (pkg == null) return ADDRESS_FIELDS;
        try {
            PackageManager pm = ctx.getPackageManager();
            String key = pkg + '@' + pm.getPackageInfo(pkg, 0).lastUpdateTime;
            String[] known = FIELDS.get(key);
            if (known != null) return known;
            Resources names = pm.getResourcesForApplication(pkg);
            List<String> has = new ArrayList<>();
            for (String id : ADDRESS_FIELDS) if (names.getIdentifier(pkg + ":id/" + id, null, null) != 0) has.add(id);
            // A browser is asked for all of them, whatever its resources seem to say.
            String[] fields = has.isEmpty() && isBrowser(pm, pkg) ? ADDRESS_FIELDS : has.toArray(new String[0]);
            FIELDS.put(key, fields);
            return fields;
        } catch (PackageManager.NameNotFoundException | RuntimeException unknown) {
            return ADDRESS_FIELDS; // such as an app of the other profile
        }
    }

    /** Whether pkg is an app that opens the pages of every host. */
    static boolean isBrowser(PackageManager pm, String pkg) {
        Intent named = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_BROWSER).setPackage(pkg);
        // Only what opens links of every host takes one without any.
        Intent web = new Intent(Intent.ACTION_VIEW, Uri.fromParts("http", "", null)).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(pkg);
        return !pm.queryIntentActivities(named, 0).isEmpty()
                || !pm.queryIntentActivities(web, PackageManager.MATCH_ALL).isEmpty();
    }
}
