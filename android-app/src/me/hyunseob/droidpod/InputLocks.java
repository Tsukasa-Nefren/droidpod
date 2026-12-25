package me.hyunseob.droidpod;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Which inputs are running right now. A full-screen input takes the screen
 * exclusively (as before); an input that names one window takes only that
 * window, so two agents driving two sides of a split screen do not block each
 * other. Every acquisition is non-blocking: a conflict is reported back at
 * once. Pure Java so the plain-JVM tests can drive it from several threads.
 */
final class InputLocks {
    static final class Result {
        final boolean ok;
        final String busyWith;
        final Integer busyWindowId;

        private Result(boolean ok, String busyWith, Integer busyWindowId) {
            this.ok = ok;
            this.busyWith = busyWith;
            this.busyWindowId = busyWindowId;
        }

        static Result granted() {
            return new Result(true, "", null);
        }

        static Result busy(String tool, Integer windowId) {
            return new Result(false, tool == null ? "" : tool, windowId);
        }
    }

    /** One running input, for status. */
    static final class Active {
        final String tool;
        final String owner;
        final Integer windowId;

        Active(String tool, String owner, Integer windowId) {
            this.tool = tool;
            this.owner = owner;
            this.windowId = windowId;
        }
    }

    private static final class Holder {
        final String tool;
        final String owner;

        Holder(String tool, String owner) {
            this.tool = tool;
            this.owner = owner;
        }
    }

    private final Object mon = new Object();
    private int exclusive;
    private String globalTool = "";
    private String globalOwner = "";
    private final Map<Integer, Holder> windows = new LinkedHashMap<>();
    /** Calls that act away from the screen, such as a reply: only {@link #betweenInputs} waits for them. */
    private int offScreen;

    /** @return false while {@link #betweenInputs} runs; else {@link #endOffScreen} has to follow */
    boolean beginOffScreen() {
        synchronized (mon) {
            if (exclusive > 0) return false;
            offScreen++;
            return true;
        }
    }

    void endOffScreen() {
        synchronized (mon) {
            offScreen--;
            mon.notifyAll();
        }
    }

    private boolean busyLocked() {
        return exclusive > 0 || !globalTool.isEmpty() || !windows.isEmpty();
    }

    /** An input that may touch any window: only when nothing else is running. */
    Result tryGlobal(String tool, String owner) {
        synchronized (mon) {
            if (!globalTool.isEmpty()) return Result.busy(globalTool, null);
            if (!windows.isEmpty()) {
                Map.Entry<Integer, Holder> first = windows.entrySet().iterator().next();
                return Result.busy(first.getValue().tool, first.getKey());
            }
            if (exclusive > 0) return Result.busy("update", null);
            globalTool = tool;
            globalOwner = owner == null ? "" : owner;
            return Result.granted();
        }
    }

    /** An input scoped to one window: runs beside inputs in other windows. */
    Result tryWindow(int windowId, String tool, String owner) {
        synchronized (mon) {
            if (!globalTool.isEmpty()) return Result.busy(globalTool, null);
            if (exclusive > 0) return Result.busy("update", null);
            Holder h = windows.get(windowId);
            if (h != null) return Result.busy(h.tool, windowId);
            windows.put(windowId, new Holder(tool, owner == null ? "" : owner));
            return Result.granted();
        }
    }

    void releaseGlobal() {
        synchronized (mon) {
            globalTool = "";
            globalOwner = "";
            mon.notifyAll();
        }
    }

    void releaseWindow(int windowId) {
        synchronized (mon) {
            windows.remove(windowId);
            mon.notifyAll();
        }
    }

    /**
     * Runs r while no input or call away from the screen runs and none may start: the updater uses
     * this to mark the start of an install. Waits for running inputs to end.
     */
    void betweenInputs(Runnable r) {
        synchronized (mon) {
            while (busyLocked() || offScreen > 0) {
                try {
                    mon.wait();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            exclusive++;
        }
        try {
            r.run();
        } finally {
            synchronized (mon) {
                exclusive--;
                mon.notifyAll();
            }
        }
    }

    /**
     * For a client that gives the screen up: returns the tool of an input of
     * its own that still runs, or null after calling whenFree if no input runs
     * at all. Inputs of others neither refuse nor delay it.
     */
    String release(String owner, Runnable whenFree) {
        synchronized (mon) {
            if (!globalTool.isEmpty() && globalOwner.equals(owner)) return globalTool;
            for (Holder h : windows.values()) if (h.owner.equals(owner)) return h.tool;
            if (!busyLocked()) whenFree.run();
            return null;
        }
    }

    /** The tool of a running input for status, e.g. "click"; empty when free. */
    String busyWith() {
        synchronized (mon) {
            if (!globalTool.isEmpty()) return globalTool;
            if (!windows.isEmpty()) return windows.values().iterator().next().tool;
            if (exclusive > 0) return "update";
            return "";
        }
    }

    boolean isBusy() {
        synchronized (mon) {
            return busyLocked();
        }
    }

    /** Drops all state; tests call this between cases. */
    void clear() {
        synchronized (mon) {
            exclusive = 0;
            globalTool = "";
            globalOwner = "";
            windows.clear();
            mon.notifyAll();
        }
    }

    List<Active> active() {
        synchronized (mon) {
            List<Active> out = new ArrayList<>();
            if (!globalTool.isEmpty()) out.add(new Active(globalTool, globalOwner, null));
            for (Map.Entry<Integer, Holder> e : windows.entrySet()) {
                out.add(new Active(e.getValue().tool, e.getValue().owner, e.getKey()));
            }
            return out;
        }
    }
}
