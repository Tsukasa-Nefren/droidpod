package me.hyunseob.droidpod;

import java.util.function.Supplier;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * How the display is turned and how big it is: every pixel in an answer belongs to that, and in the picture of another
 * layout the same pixel is another app's. An answer tells tsfunnel its layout beside the result. tsfunnel remembers it
 * for each client and sends it with plain coordinates, which are refused once the phone was folded or turned.
 */
final class ScreenLayout {
    /**
     * After a turn Android lists the windows and views from before for a moment, or some of each: 0.25 s on the
     * emulator, and apps then lay themselves out. Nothing is read for a client until it is over.
     */
    static final long TURN_MS = 1000;
    /** The layout of the content that the call on this thread read last. */
    private static final ThreadLocal<String> read = new ThreadLocal<>();
    /** And the {@link AppWindows} it lists or shows. */
    private static final ThreadLocal<String> readApps = new ThreadLocal<>(), appsBefore = new ThreadLocal<>();
    /** Follows the layout when the on-screen keyboard is open. Such an answer tells where its keys are. */
    private static final String KEYBOARD = "+keyboard";
    private String last;
    private long changedAt;

    static String of(int[] size, int rotation) {
        return size[0] + "x" + size[1] + "@" + (rotation & 3) * 90;
    }

    /** How long it takes until a turn is over, for the layout seen now. A first look finds no turn. */
    synchronized long turning(String layout, long now) {
        if (!layout.equals(last)) {
            changedAt = last == null ? now - TURN_MS : now;
            last = layout;
        }
        return Math.max(0, changedAt + TURN_MS - now);
    }

    /** @param layout as it was before the read, so that a turn in the middle of it counts as one after it; or null */
    static void reads(String layout, boolean keyboard) {
        read.set(layout != null && keyboard ? layout + KEYBOARD : layout);
    }

    static void readsApps(String apps) {
        readApps.set(apps);
    }

    /** @param apps those before an input into what is on the screen, or null for one that says itself what is to be there */
    static void appsBefore(String apps) {
        appsBefore.set(apps);
    }

    /** Whether coordinates from an answer in the layout seen are from a display as it is in now. */
    static boolean fits(String seen, String now) {
        return seen.equals(now) || seen.equals(now + KEYBOARD);
    }

    /** Whether a caller who saw this layout last, or "" for none, was told of an open keyboard or cannot know better. */
    static boolean mayTouchKeys(String seen) {
        return seen.isEmpty() || seen.endsWith(KEYBOARD);
    }

    /** Adds the layout to an answer that shows where something is. One without a list of windows shows single places only. */
    static void tell(JSONObject answer, JSONObject result, String coordsFrom) throws JSONException {
        String layout = read.get();
        if (layout == null || result == null) return;
        JSONObject screen = result.optJSONObject("screen");
        boolean open = layout.endsWith(KEYBOARD);
        // Only a picture and what is read from one show the keys; a node that was found can lie under them.
        boolean told = (screen == null ? result : screen).optBoolean("ime_visible", open && (result.has("base64") || result.has("lines")));
        if (open) layout = layout.substring(0, layout.length() - KEYBOARD.length());
        // Coordinates from before a turn that were refused for another reason, such as a slot that has another name
        // now: what that answer lists is no look, so that the next try is told of the turn.
        String refused = result.optString("error_code");
        if (!coordsFrom.isEmpty() && !fits(coordsFrom, layout) && !refused.isEmpty() && !"stale_screenshot".equals(refused)) return;
        answer.put("layout", told ? layout + KEYBOARD : layout);
        if (screen == null && !result.has("windows") && !result.has("base64")) answer.put("layout_places", true);
    }

    /**
     * Adds the app windows to an answer that has a layout: those it shows, or else those there are now. A refusal without
     * a screen is no look, also when it lists the windows: the slot named for old coordinates can be gone.
     *
     * @param script its caller goes on with the coordinates it has, whatever screen comes with the answer to an input
     */
    static void tellApps(JSONObject answer, JSONObject result, boolean script, Supplier<String> now) throws JSONException {
        if (!answer.has("layout")) return;
        String outcome = result.optString("outcome");
        boolean shown = !answer.has("layout_places"), sent = BridgeException.SENT.equals(outcome) || BridgeException.UNKNOWN.equals(outcome);
        if (!sent && result.has("error_code") && !result.has("screen")) return;
        String apps = shown ? readApps.get() : null;
        if (apps == null) apps = now.get();
        // An input that changed no window says nothing about what its client saw: that can be from before a change.
        if (sent && !shown && !script && apps.equals(appsBefore.get())) apps = "";
        answer.put("apps", sent && (!shown || script) ? AppWindows.UNSEEN + apps : apps);
    }
}
