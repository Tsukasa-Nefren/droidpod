package me.hyunseob.droidpod;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Who takes a share, by the names in Android's Share menu. That menu also has
 * places without an icon on the home screen, such as Bluetooth, and an app can
 * be listed there under another name, or several times.
 *
 * <p>Protected apps and other DroidPods are left out from the start, so no
 * answer names one of them.
 */
final class ShareTargets {
    private static final int MAX_LISTED = 8;

    /** One entry of the Share menu. */
    static final class Target {
        final String pkg;
        final String activity;
        final String label;
        /** The app's own name. */
        final String app;

        Target(String pkg, String activity, String label, String app) {
            this.pkg = pkg;
            this.activity = activity;
            this.label = label;
            this.app = app;
        }
    }

    private final Context ctx;
    private final List<Target> targets = new ArrayList<>();
    /** The names under the icons on the home screen, with their packages; read when a name is looked up. */
    private Map<String, List<String>> icons;

    ShareTargets(Context ctx, Intent send) {
        this.ctx = ctx;
        PackageManager pm = ctx.getPackageManager();
        boolean guard = Prefs.sensitiveGuardEnabled(ctx);
        SensitiveApps apps = Prefs.sensitiveApps(ctx);
        for (ResolveInfo r : pm.queryIntentActivities(send, PackageManager.MATCH_DEFAULT_ONLY)) {
            ActivityInfo a = r.activityInfo;
            // As the Share menu does: what this app may not start is not on offer.
            if (a == null || !a.exported || (a.permission != null
                    && ctx.checkSelfPermission(a.permission) != PackageManager.PERMISSION_GRANTED)) continue;
            if (Edition.isOther(a.packageName) || (guard && apps.covers(a.packageName))) continue;
            targets.add(new Target(a.packageName, a.name, String.valueOf(r.loadLabel(pm)),
                    a.applicationInfo == null ? a.packageName : String.valueOf(pm.getApplicationLabel(a.applicationInfo))));
        }
    }

    /**
     * Turns share into the one for the app that query means, by package, by a name in the Share menu or
     * by the app's name, never guessing between several apps. A name that stands for one of several
     * places in an app leads there; otherwise Android asks which one to use.
     *
     * @return the package, or null when no app that takes this is meant
     */
    String aim(Intent share, String query) throws BridgeException, JSONException {
        String q = query.trim().toLowerCase();
        Predicate<String> same = s -> s.toLowerCase().equals(q), like = s -> s.toLowerCase().contains(q);
        List<Target> hits = matching(t -> same.test(t.pkg));
        boolean byPackage = !hits.isEmpty();
        if (!byPackage) hits = matching(t -> named(t, same));
        Predicate<String> how = same, inPackage = same;
        if (hits.isEmpty()) {
            // The full name of an app that does not take this is not a part of another one's.
            for (Map.Entry<String, List<String>> icon : icons().entrySet()) {
                if (same.test(icon.getKey()) || icon.getValue().contains(query.trim())) return null;
            }
            how = like;
            // com.google.android.gm is not com.google.android.gms.
            Predicate<String> part = SensitiveApps.isEntry(q)
                    ? s -> ("." + s + ".").toLowerCase().contains("." + q + ".") : like;
            inPackage = part;
            hits = matching(t -> part.test(t.pkg) || named(t, like));
        }
        // Nothing can be shared with DroidPod, so it is no rival to an app.
        if (packages(hits).size() > 1) hits.removeIf(t -> BridgeService.PACKAGE.equals(t.pkg));
        if (hits.isEmpty()) return null;
        int apps = packages(hits).size();
        if (apps > 1) {
            throw list(BridgeException.notSent("ambiguous_app", apps + " apps match \"" + query + "\"."), hits);
        }
        String pkg = hits.get(0).pkg;
        if (!byPackage && !BridgeService.PACKAGE.equals(pkg) && protectedOne(how, inPackage)) {
            throw list(BridgeException.notSent("ambiguous_app",
                    "Several apps match \"" + query + "\", and one of them is protected."), hits);
        }
        share.setPackage(pkg);
        Target place = null;
        int places = 0;
        for (Target t : hits) {
            if (!how.test(t.label)) continue;
            place = t;
            places++;
        }
        // A part of a name that the app has as well means the app.
        if (places == 1 && how != same && like.test(place.app) && !place.label.equals(place.app)) places = 0;
        if (places == 1 && matching(t -> t.pkg.equals(pkg)).size() > 1) share.setClassName(pkg, place.activity);
        return pkg;
    }

    /** Whether a protected app matches as well. It is not on offer, but it may be the one that was meant. */
    private boolean protectedOne(Predicate<String> name, Predicate<String> inPackage) {
        if (!Prefs.sensitiveGuardEnabled(ctx)) return false;
        SensitiveApps apps = Prefs.sensitiveApps(ctx);
        for (Map.Entry<String, List<String>> icon : icons().entrySet()) {
            for (String pkg : icon.getValue()) {
                if (apps.covers(pkg) && !Edition.isOther(pkg)
                        && (name.test(icon.getKey()) || inPackage.test(pkg))) return true;
            }
        }
        return false;
    }

    boolean has(String pkg) {
        return packages(targets).containsKey(pkg);
    }

    /** Adds up to 8 of the apps that take this to a refusal, when there are any. */
    BridgeException offer(BridgeException e) throws JSONException {
        List<Target> others = matching(t -> !BridgeService.PACKAGE.equals(t.pkg));
        return others.isEmpty() ? e : list(e, others);
    }

    private List<Target> matching(Predicate<Target> which) {
        List<Target> out = new ArrayList<>();
        for (Target t : targets) if (which.test(t)) out.add(t);
        return out;
    }

    private boolean named(Target t, Predicate<String> name) {
        if (name.test(t.label) || name.test(t.app)) return true;
        for (Map.Entry<String, List<String>> icon : icons().entrySet()) {
            if (icon.getValue().contains(t.pkg) && name.test(icon.getKey())) return true;
        }
        return false;
    }

    private Map<String, List<String>> icons() {
        if (icons != null) return icons;
        icons = new LinkedHashMap<>();
        PackageManager pm = ctx.getPackageManager();
        Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        for (ResolveInfo r : pm.queryIntentActivities(main, 0)) {
            icons.computeIfAbsent(String.valueOf(r.loadLabel(pm)), k -> new ArrayList<>()).add(r.activityInfo.packageName);
        }
        return icons;
    }

    /** The packages of these targets, each with how many of them it has. */
    private static Map<String, Integer> packages(List<Target> of) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Target t : of) out.merge(t.pkg, 1, Integer::sum);
        return out;
    }

    /**
     * Adds one entry per app to e: its name in the Share menu, or the app's own when it is there several
     * times. Says how many there are when not all are listed.
     */
    private BridgeException list(BridgeException e, List<Target> of) throws JSONException {
        JSONArray out = new JSONArray();
        Map<String, Integer> all = packages(targets);
        Set<String> pkgs = packages(of).keySet();
        for (String pkg : pkgs) {
            if (out.length() >= MAX_LISTED) break;
            Target t = matching(x -> x.pkg.equals(pkg)).get(0);
            out.put(new JSONObject().put("name", all.get(pkg) == 1 ? t.label : t.app).put("package", pkg));
        }
        if (pkgs.size() > out.length()) e.put("candidates_total", pkgs.size());
        return e.put("candidates", out);
    }
}
