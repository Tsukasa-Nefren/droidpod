package me.hyunseob.droidpod;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Remembers what became of the calls that carried an operation_id, so that a
 * retry gets the first call's result instead of acting twice.
 *
 * <p>An id is chosen by the caller, so it means something only together with
 * who chose it and what it was chosen for. The entry is therefore keyed by the
 * client as well, and it remembers a fingerprint of the request: the same id
 * from another client is a different operation, and the same id with another
 * request is refused rather than answered with a result that is not its own.
 * With a {@link Store} the entries outlive the process. Both the key and the
 * fingerprint are hashes, so that what is saved tells nothing about either.
 * Plain Java, so it runs in the JVM tests.
 */
final class OperationLog {
    /** Nothing known under this id: the caller goes ahead and must call {@link #finish}. */
    static final int FRESH = 0;
    /** The first call with this id has not come back yet. */
    static final int IN_FLIGHT = 1;
    /** The first call finished; {@link Claim#result} is what it returned. */
    static final int DONE = 2;
    /** The id was used before, by the same client, for a different request. */
    static final int CONFLICT = 3;
    /** The first call with this id was cut off, by the end of the process or a fault: it may have done its work or not. */
    static final int LOST = 4;

    /** Saved entries older than this are dropped when they are read. */
    static final long KEPT_MS = 24 * 60 * 60 * 1000L;

    /** Where entries are saved. When it fails, they are forgotten with the process and nothing else changes. */
    interface Store {
        /** All that is saved, in any order. */
        Map<String, String> load();

        /**
         * @param value null to drop the key
         * @param now whether it has to be on disk before this returns
         */
        void save(String key, String value, boolean now);
    }

    static final class Claim {
        final int state;
        final String result;

        Claim(int state, String result) {
            this.state = state;
            this.result = result;
        }
    }

    private static final class Entry {
        final String print;
        /** Null while in flight, and when {@link #lost}. */
        final String result;
        final boolean lost;

        Entry(String print, String result, boolean lost) {
            this.print = print;
            this.result = result;
            this.lost = lost;
        }
    }

    private final LinkedHashMap<String, Entry> entries;
    private Store store;

    OperationLog(final int max) {
        entries = new LinkedHashMap<String, Entry>() {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Entry> eldest) {
                if (size() <= max) return false;
                save(eldest.getKey(), null, false);
                return true;
            }
        };
    }

    private static String key(String client, String id) {
        // Length-prefixed, so no choice of id can run into another client's entries.
        String c = client == null ? "" : client;
        return c.length() + ":" + c + id;
    }

    private static String hash(String s) {
        try {
            StringBuilder out = new StringBuilder(64);
            for (byte b : MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8))) {
                out.append(Character.forDigit(b >> 4 & 15, 16)).append(Character.forDigit(b & 15, 16));
            }
            return out.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    /** Hashed together with the id, so that a short message cannot be found by trying. */
    private static String print(String client, String id, String print) {
        return hash(key(client, id) + "\n" + print);
    }

    /** Takes up what an earlier process left in s, and saves there from now on. Only the first call does anything. */
    synchronized void open(Store s) {
        if (store != null) return;
        store = s;
        try {
            Map<String, String> saved = s.load();
            List<String> keys = new ArrayList<>(saved.keySet());
            Collections.sort(keys, Comparator.comparingLong(k -> savedAt(saved.get(k))));
            // Android's other clock starts again with the phone.
            long now = System.currentTimeMillis();
            for (String k : keys) {
                String[] v = saved.get(k).split(" ", 3);
                if (v.length < 2 || Math.abs(now - savedAt(saved.get(k))) > KEPT_MS) save(k, null, false);
                else if (!entries.containsKey(k)) entries.put(k, new Entry(v[1], v.length > 2 ? v[2] : null, v.length == 2));
            }
        } catch (RuntimeException e) {
            // As if nothing had been saved.
        }
    }

    private static long savedAt(String value) {
        try {
            return Long.parseLong(value.substring(0, value.indexOf(' ')));
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private void save(String key, String value, boolean now) {
        if (store == null) return;
        try {
            store.save(key, value == null ? null : System.currentTimeMillis() + " " + value, now);
        } catch (RuntimeException e) {
            // The call itself matters more.
        }
    }

    /**
     * Claims id for a request with this fingerprint.
     *
     * @param client who is calling; empty when unknown, which is a caller of its own
     */
    synchronized Claim begin(String client, String id, String print) {
        String k = hash(key(client, id)), p = print(client, id, print);
        Entry e = entries.get(k);
        if (e == null) {
            entries.put(k, new Entry(p, null, false));
            save(k, p, true);
            return new Claim(FRESH, null);
        }
        if (!e.print.equals(p)) return new Claim(CONFLICT, null);
        if (e.lost) return new Claim(LOST, null);
        return e.result == null ? new Claim(IN_FLIGHT, null) : new Claim(DONE, e.result);
    }

    /** What the finished call with this id returned, or null when this client has none. */
    synchronized String result(String client, String id) {
        Entry e = entries.get(hash(key(client, id)));
        return e == null ? null : e.result;
    }

    /**
     * Ends a {@link #FRESH} claim.
     *
     * @param result what to hand to a retry, or null when nothing was
     *     delivered, so that the same id may try again
     */
    void finish(String client, String id, String print, String result) {
        finish(client, id, print, result, result);
    }

    /** Ends a {@link #FRESH} claim of which nobody knows what it did. What {@link #begin} has saved says so already. */
    synchronized void lose(String client, String id, String print) {
        entries.put(hash(key(client, id)), new Entry(print(client, id, print), null, true));
    }

    /** @param saved what a retry gets instead of result once the process has ended */
    synchronized void finish(String client, String id, String print, String result, String saved) {
        String k = hash(key(client, id)), p = print(client, id, print);
        if (result == null) entries.remove(k);
        else entries.put(k, new Entry(p, result, false));
        save(k, result == null ? null : p + " " + saved, false);
    }
}
