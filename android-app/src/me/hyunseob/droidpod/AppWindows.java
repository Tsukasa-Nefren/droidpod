package me.hyunseob.droidpod;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Which app lies where. An answer tells tsfunnel the app windows beside its {@link ScreenLayout}, and plain coordinates
 * come back with those that their client was told of last. Where another app lies now, or the same window is somewhere
 * else, they are refused: the owner, a call or another client changed the screen since. What the client's own input
 * brings up after its answer is no such change. Pure Java so the plain-JVM tests cover the edge cases.
 */
final class AppWindows {
    static final class Win {
        final int id;
        /** The package, or "" while the window shows nothing that tells. */
        final String app;
        final int left, top, right, bottom;

        Win(int id, String app, int left, int top, int right, int bottom) {
            this.id = id;
            this.app = app == null ? "" : app;
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }

        private boolean sameSize(Win o) {
            return right - left == o.right - o.left && bottom - top == o.bottom - o.top;
        }

        private boolean samePlace(Win o) {
            return left == o.left && top == o.top && sameSize(o);
        }

        private boolean meets(Win o) {
            return left < o.right && o.left < right && top < o.bottom && o.top < bottom;
        }
    }

    /** One input of a client, from its start on. */
    static final class Input {
        private final String client;
        private final Win window;
        private final long start;
        private long end = Long.MAX_VALUE;

        private Input(String client, Win window, long start) {
            this.client = client;
            this.window = window;
            this.start = start;
        }
    }

    /** Before the list of an answer that shows no screen: its client knows what it did, not yet what that led to. */
    static final String UNSEEN = "~";
    /**
     * How long after an input a window counts as brought up by it. An app that a link opens takes up to 1.3 s on the
     * emulator, and an input that does not settle is answered after 0.1 s.
     */
    static final long OPENS_MS = 3000;
    static final String OTHER_APP = "Another app is at this place now", MOVED = "This window has moved";
    private static final int INPUTS = 16, WINDOWS = 64;

    /** The newest first. */
    private final ArrayDeque<Input> inputs = new ArrayDeque<>();
    /** When a window came, went or moved last. */
    private final LinkedHashMap<Integer, Long> changes = new LinkedHashMap<>();

    /** @param windows topmost first */
    static String list(List<Win> windows) {
        StringBuilder sb = new StringBuilder();
        for (Win w : windows) {
            if (sb.length() > 0) sb.append(';');
            sb.append(w.id).append(',').append(w.app).append(',').append(w.left).append(',').append(w.top)
                    .append(',').append(w.right).append(',').append(w.bottom);
        }
        return sb.toString();
    }

    private static List<Win> read(String list) {
        List<Win> out = new ArrayList<>();
        for (String s : list.split(";")) {
            String[] f = s.split(",");
            if (f.length != 6) continue;
            out.add(new Win(Integer.parseInt(f[0]), f[1], Integer.parseInt(f[2]), Integer.parseInt(f[3]),
                    Integer.parseInt(f[4]), Integer.parseInt(f[5])));
        }
        return out;
    }

    /** @param window where the input goes, or null for one that is not kept to a window */
    synchronized Input begins(String client, Win window, long now) {
        Input in = new Input(client, window, now);
        inputs.addFirst(in);
        if (inputs.size() > INPUTS) inputs.removeLast();
        return in;
    }

    /** @param sent false when it did nothing */
    synchronized void ends(Input in, boolean sent, long now) {
        if (sent) in.end = now;
        else inputs.remove(in);
    }

    synchronized void changed(int windowId, long now) {
        changes.remove(windowId);
        changes.put(windowId, now);
        if (changes.size() > WINDOWS) changes.remove(changes.keySet().iterator().next());
    }

    /**
     * Whether w came, went or moved right after an input of client. With two clients the last input before that counts,
     * also one still under way, unless it was the other one's in another part of the screen.
     */
    private boolean broughtBy(String client, Win w, long now) {
        Long at = changes.get(w.id);
        long time = at == null ? now : at; // Android's report is still on its way
        for (Input in : inputs) {
            boolean own = in.client.equals(client), done = in.end != Long.MAX_VALUE;
            if (in.start > time || (own ? !done : in.window != null && !in.window.meets(w))) continue;
            return own && time <= in.end + OPENS_MS;
        }
        return false;
    }

    /**
     * What is different at x, y from what client was told last, or null. Nothing is where no app window was or is.
     *
     * @param seen the list of that answer
     * @param named the window whose own pixels the coordinates are, when it was named by its id or package, else -1:
     *     they are good wherever it is, as long as it has its size
     */
    synchronized String change(String seen, List<Win> windows, int x, int y, int named, String client, long now) {
        boolean unseen = seen.startsWith(UNSEEN);
        List<Win> before = read(unseen ? seen.substring(UNSEEN.length()) : seen);
        Win is = named < 0 ? top(windows, x, y) : byId(windows, named);
        Win was = named < 0 ? top(before, x, y) : byId(before, named);
        if (is == null || was == null) return null;
        Win from = byId(before, is.id);
        // Two pages of an app that replace each other are the same app. Of a window without content nothing is known.
        if (was.id == is.id || was.app.equals(is.app) || was.app.isEmpty()) {
            boolean stays = from == null || (named < 0 ? from.samePlace(is) : from.sameSize(is));
            return stays || unseen && broughtBy(client, is, now) ? null : MOVED;
        }
        // Apps that were there and changed places are nobody's opening or closing.
        // What the client's input opened, or what it uncovered: not what somebody opened there later.
        boolean own = unseen && (from == null ? broughtBy(client, is, now)
                : byId(windows, was.id) == null && broughtBy(client, was, now));
        return own ? null : OTHER_APP;
    }

    /**
     * Whether the app of is came to that place without client knowing: it was told last of another one there. For an input
     * that names a place only, and would do its work in whatever app is there.
     */
    synchronized boolean isOther(String seen, Win is, String client, long now) {
        boolean unseen = seen.startsWith(UNSEEN), other = false;
        for (Win was : read(unseen ? seen.substring(UNSEEN.length()) : seen)) {
            if (!was.meets(is)) continue;
            if (was.id == is.id || was.app.equals(is.app) || was.app.isEmpty()) return false;
            other = true;
        }
        return other && !(unseen && broughtBy(client, is, now));
    }

    private static Win top(List<Win> windows, int x, int y) {
        for (Win w : windows) if (x >= w.left && x < w.right && y >= w.top && y < w.bottom) return w;
        return null;
    }

    private static Win byId(List<Win> windows, int id) {
        for (Win w : windows) if (w.id == id) return w;
        return null;
    }
}
