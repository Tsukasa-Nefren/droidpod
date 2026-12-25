package me.hyunseob.droidpod;

import android.os.Build;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Hands one walk through a window the children of its nodes, and from Android 13 on has the app deliver what
 * comes next along with the node that is asked for. Each question waits for the app's main thread; Android's
 * own way is to send the one node first and the others later, which a walk that goes straight on overtakes.
 *
 * <p>An answer of long texts can be too large to be sent. Android then says nothing for five seconds, so such
 * a question is asked on a thread of its own, and after a moment the node is asked for alone. When that works,
 * the window is read node by node for a while.
 */
final class NodeBlocks {
    /** A question for a node and as many others as Android takes in one answer: what is below it, and with a flag beside it. */
    private static final int FLAGS = AccessibilityNodeInfo.FLAG_PREFETCH_DESCENDANTS_HYBRID
            | AccessibilityNodeInfo.FLAG_PREFETCH_UNINTERRUPTIBLE;
    /** How long an app has for a block before it is asked for the node alone, and then for a block that still did not come. */
    private static final long BLOCK_MS = 300, LATE_MS = 100;
    /** The next page in the window may be an ordinary one again. */
    private static final long SINGLY_MS = 180_000;
    /** A node with more children than this is a long page or list, most of it out of view: see {@link Ask#children}. */
    private static final int MANY = 100;
    /** How many of those are asked for at once: first so many, then twice as many each time. */
    private static final int FIRST_PART = 64, LARGEST_PART = 1024;
    /** The windows that are read node by node, and until when. */
    private static final Map<Integer, Long> SINGLY = new ConcurrentHashMap<>();

    /** The top of the window, until that was asked for with all that is next below it. */
    private AccessibilityNodeInfo top;
    /** The last node was not among those that were sent, so the next one is probably not either. */
    private boolean used;
    /** Android has a copy of the nodes it was sent. What takes longer than that came from the app. */
    private long copyNanos = 100_000;

    /** The node with many children that the walk is at, and those of them that came last, from an index on. */
    private AccessibilityNodeInfo many;
    private AccessibilityNodeInfo[] part;
    private int partFrom;

    /** The last node a child of which was gone: it was asked for again, and may be gone itself. */
    private AccessibilityNodeInfo renewed;
    private boolean isGone;
    /** Only the parts of a long list come together, and nothing of what is in them: for a walk that goes no further down. */
    private final boolean flat;

    NodeBlocks() {
        flat = true;
    }

    /** @param root where the walk starts */
    NodeBlocks(AccessibilityNodeInfo root) {
        flat = false;
        if (Build.VERSION.SDK_INT >= 33 && !isReadSingly(root.getWindowId()) && Ask.parent(root) == null) top = root;
    }

    /** Null for one that is gone. When the app has put another in its place since it told of n, that is the one. */
    AccessibilityNodeInfo child(AccessibilityNodeInfo n, int index) {
        AccessibilityNodeInfo c = index >= n.getChildCount() ? null : n.getChildCount() > MANY ? childOfMany(n, index)
                : flat ? Ask.child(n, index) : inBlock(n, index);
        if (c != null) return c;
        if (renewed != n) {
            renewed = n;
            isGone = !Ask.refresh(n);
        }
        return isGone || index >= n.getChildCount() ? null : Ask.child(n, index);
    }

    private AccessibilityNodeInfo inBlock(AccessibilityNodeInfo n, int index) {
        Answer<AccessibilityNodeInfo> block = null;
        if (used && !isReadSingly(n.getWindowId())) {
            used = false;
            AccessibilityNodeInfo whole = top;
            top = null;
            Ask.ready();
            block = Answer.to(whole == null ? () -> n.getChild(index, FLAGS | AccessibilityNodeInfo.FLAG_PREFETCH_SIBLINGS) : () -> {
                AccessibilityWindowInfo w = whole.getWindow();
                return w == null ? null : w.getRoot(FLAGS);
            });
            if (block != null && Ask.await(block, BLOCK_MS) && block.value() != null && whole == null) {
                // It was there already: this phone takes longer for a copy.
                if (block.nanos() < copyNanos) copyNanos *= 2;
                return block.value();
            }
        }
        long at = SystemClock.elapsedRealtimeNanos();
        AccessibilityNodeInfo c = Ask.child(n, index);
        boolean asked = SystemClock.elapsedRealtimeNanos() - at > copyNanos;
        if (block == null || block.value() != null) used |= asked && Build.VERSION.SDK_INT >= 33;
        else if (c != null && (block.isThere() ? block.value() == null : asked && !Ask.await(block, LATE_MS))) readSingly(n.getWindowId());
        return c;
    }

    /** A walk goes through them one by one, forwards or backwards. */
    private AccessibilityNodeInfo childOfMany(AccessibilityNodeInfo n, int index) {
        if (many != n) {
            many = n;
            part = new AccessibilityNodeInfo[0];
            partFrom = 0;
        }
        if (index < partFrom || index >= partFrom + part.length) {
            int size = Math.min(Math.max(FIRST_PART, part.length * 2), LARGEST_PART);
            boolean back = index < partFrom;
            partFrom = back ? Math.max(0, index + 1 - size) : index;
            part = Ask.children(n, partFrom, back ? index + 1 : Math.min(n.getChildCount(), index + size));
        }
        return part[index - partFrom];
    }

    private static boolean isReadSingly(int window) {
        Long until = SINGLY.get(window);
        return until != null && SystemClock.uptimeMillis() < until;
    }

    private static void readSingly(int window) {
        long now = SystemClock.uptimeMillis();
        SINGLY.values().removeIf(until -> until <= now);
        SINGLY.put(window, now + SINGLY_MS);
    }
}
