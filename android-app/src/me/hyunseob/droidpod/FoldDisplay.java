package me.hyunseob.droidpod;

/**
 * The two displays of the Galaxy Z Fold6: the almost square inner one
 * (1856 x 2160) and the tall cover one (968 x 2376). Android swaps them behind
 * the same display id, so the shape tells them apart.
 * Pure Java so the plain-JVM tests cover it.
 */
final class FoldDisplay {
    static final String INNER = "inner";
    static final String COVER = "cover";
    static final int INNER_WIDTH = 1856;
    static final int INNER_HEIGHT = 2160;

    private FoldDisplay() {
    }

    /** The display in use, from its current size in either orientation. */
    static String panel(int width, int height) {
        long shortSide = Math.min(width, height), longSide = Math.max(width, height);
        return shortSide > 0 && shortSide * 100 >= longSide * 70 ? INNER : COVER;
    }

    static boolean isInner(int width, int height) {
        return INNER.equals(panel(width, height));
    }
}
