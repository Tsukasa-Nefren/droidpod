package me.hyunseob.droidpod;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** When each window last reported something. Events that name no window share the id -1. */
final class WindowEvents {
    /** Android gives every new window a new id, so the ones that were quiet for longest are dropped. */
    private static final int MAX = 64;

    /** Window id to the time of its last event and of its last structural one, the latest at the end. */
    private final Map<Integer, long[]> at = new LinkedHashMap<Integer, long[]>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Integer, long[]> eldest) {
            return size() > MAX;
        }
    };

    synchronized void note(int windowId, long time, boolean structural) {
        long[] t = at.remove(windowId);
        if (t == null) t = new long[2];
        t[0] = time;
        if (structural) t[1] = time;
        at.put(windowId, t);
    }

    /** The time of the last event of any window but these, or 0. */
    synchronized long last(boolean structural, Set<Integer> but) {
        long last = 0;
        for (Map.Entry<Integer, long[]> e : at.entrySet()) {
            if (!but.contains(e.getKey())) last = Math.max(last, e.getValue()[structural ? 1 : 0]);
        }
        return last;
    }
}
