package me.hyunseob.droidpod;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** A walk has the app deliver many nodes in one answer, and does without when such an answer does not come. */
@RunWith(RobolectricTestRunner.class)
@Config(shadows = {SlowApps.Window.class, SlowApps.View.class, SlowApps.Service.class})
public class NodeBlocksTest {
    private static final String APP = "com.example.app";

    @Before
    public void installedSetUpAndLive() {
        TestApp.reset();
        A11y.reset();
        SlowApps.reset();
        TestApp.prefs().edit().putBoolean(Prefs.KEY_SETUP_COMPLETED, true).commit();
        // The very first block loads classes and starts a thread, which can take longer than a block may.
        for (int i = 0; i < 20; i++) {
            A11y.reset();
            Node page = page();
            new A11y().app("App", page);
            SlowApps.takes(APP, 20);
            walked(page);
            int asked = SlowApps.asked(APP);
            SlowApps.reset();
            if (asked == 2) break;
        }
        A11y.reset();
    }

    @After
    public void nobodyWaits() {
        SlowApps.reset();
    }

    /** Six rows with two labels each: 19 nodes and the root. */
    private static Node page() {
        Node list = Node.of(APP, "android.widget.LinearLayout", 0, 0, 320, 480);
        for (int i = 0; i < 6; i++) {
            list.add(Node.of(APP, "android.widget.FrameLayout", 0, 80 * i, 320, 80 * i + 80).click().add(
                    Node.of(APP, "android.widget.TextView", 0, 80 * i, 320, 80 * i + 40).text("Row " + i),
                    Node.of(APP, "android.widget.TextView", 0, 80 * i + 40, 320, 80 * i + 80).text("Summary of " + i)));
        }
        return Node.of(APP, "android.widget.FrameLayout", 0, 0, 320, 480).add(list);
    }

    private static List<String> walked(Node root) {
        List<String> out = new ArrayList<>();
        PhoneAccessibilityService.walk(root.info, n -> out.add(n.getClassName() + " " + n.getText()));
        return out;
    }

    @Test
    public void aSlowAppIsAskedTwiceForAWholeScreen() throws Exception {
        A11y a = new A11y();
        Node page = page();
        a.app("App", page);
        SlowApps.takes(APP, 100);
        assertEquals(20, walked(page).size());
        assertEquals("its first node, then all of it", 2, SlowApps.asked(APP));
        assertEquals("nothing new to ask", 20, walked(page).size());
        assertEquals(0, SlowApps.asked(APP));
        a.capture("{}");
        assertTrue("the root and what the tree needs besides", SlowApps.asked(APP) <= 6);
    }

    /** More than one answer holds, and a walk that starts further down. */
    @Test
    public void aLongScreenTakesAFewAnswers() throws Exception {
        A11y a = new A11y();
        Node list = Node.of(APP, "android.widget.LinearLayout", 0, 0, 320, 480);
        for (int i = 0; i < 10; i++) {
            Node row = Node.of(APP, "android.widget.FrameLayout", 0, 40 * i, 320, 40 * i + 40);
            for (int k = 0; k < 10; k++) row.add(Node.of(APP, "android.widget.TextView", 32 * k, 40 * i, 32 * k + 32, 40 * i + 40).text(i + "." + k));
            list.add(row);
        }
        Node page = Node.of(APP, "android.widget.FrameLayout", 0, 0, 320, 480).add(list);
        a.app("App", page);
        SlowApps.takes(APP, 100);
        assertEquals(112, walked(page).size());
        int asked = SlowApps.asked(APP);
        assertTrue("asked " + asked, asked <= 15);
        a.service.clearCache();
        assertEquals(111, walked(list).size());
        asked = SlowApps.asked(APP);
        assertTrue("asked " + asked, asked <= 25);
    }

    @Test
    public void theTreeIsTheSameEitherWay() throws Exception {
        String one = tree(), many;
        SlowApps.hasLongTexts(APP);
        many = tree();
        assertEquals(many, one);
        assertTrue(one, one.contains("Row 5") && one.contains("Summary of 5"));
    }

    private static String tree() throws Exception {
        A11y a = new A11y();
        a.app("App", page());
        SlowApps.takes(APP, 20);
        return a.capture("{}").replaceAll("\\[\\d+\\]|\"(tree_id|ts)\":\\d+", "");
    }

    /** With very long texts a block never arrives. That costs a moment once, and no node. */
    @Test
    public void aBlockTooLargeToSendIsGivenUpAndNotAskedForAgain() throws Exception {
        A11y a = new A11y();
        Node page = page();
        a.app("App", page);
        SlowApps.takes(APP, 20);
        SlowApps.hasLongTexts(APP);
        long at = System.nanoTime();
        assertEquals(20, walked(page).size());
        long ms = (System.nanoTime() - at) / 1_000_000;
        assertTrue("took " + ms, ms < 900);
        assertEquals(1, SlowApps.blocks());
        assertEquals(20, walked(page).size());
        assertEquals("known by now", 0, SlowApps.blocks());
    }

    /** Four answers can be on their way. A walk that finds all threads waiting does not wait for them. */
    @Test
    public void waitingThreadsHoldUpNobody() throws Exception {
        SlowApps.takes(APP, 20);
        SlowApps.hasLongTexts(APP);
        for (int i = 0; i < 4; i++) {
            A11y.reset();
            Node page = page();
            new A11y().app("App", page);
            assertEquals(20, walked(page).size());
        }
        assertEquals(4, SlowApps.blocks());
        A11y.reset();
        Node page = page();
        new A11y().app("App", page);
        long at = System.nanoTime();
        assertEquals(20, walked(page).size());
        long ms = (System.nanoTime() - at) / 1_000_000;
        assertTrue("took " + ms, ms < 250);
        assertEquals(0, SlowApps.blocks());
    }

    /** A page of so many rows with one label each, of which only some are on the screen: the browser puts the others on its edge. */
    private static Node longPage(int rows, int firstShown, int shown) {
        Node page = web(Node.of(APP, "android.webkit.WebView", 0, 0, 320, 480));
        for (int i = 0; i < rows; i++) {
            int top = i < firstShown ? 0 : i >= firstShown + shown ? 480 : 40 * (i - firstShown);
            boolean seen = i >= firstShown && i < firstShown + shown;
            Node row = web(Node.of(APP, "android.view.View", 0, top, 320, seen ? top + 40 : top)), label = web(Node.of(APP, "android.widget.TextView", 0, top, 320, seen ? top + 40 : top)).text("Row " + i);
            page.add((seen ? row : row.invisible()).add(seen ? label : label.invisible()));
        }
        return Node.of(APP, "android.widget.FrameLayout", 0, 0, 320, 480).add(page);
    }

    private static Node web(Node n) {
        n.info.getExtras().putCharSequence("AccessibilityNodeInfo.chromeRole", "x");
        return n;
    }

    private static List<String> rows(int from, int to) {
        List<String> out = new ArrayList<>();
        for (int i = from; i < to; i++) out.add("android.widget.TextView Row " + i);
        return out;
    }

    /** Everything of it, in its order, whether a read goes through it forwards (the tree) or backwards (a search). */
    @Test
    public void severalThreadsAskForTheRowsOfALongPage() throws Exception {
        for (int first : new int[] {0, 700, 988}) {
            A11y a = new A11y();
            Node page = longPage(1000, first, 12);
            a.app("App", page);
            SlowApps.reset();
            SlowApps.reallyTakes(APP, 1);
            List<String> seen = walked(page);
            seen.removeIf(s -> !s.contains("Row"));
            assertEquals(rows(first, first + 12), seen);
            int asked = SlowApps.asked(APP), helped = SlowApps.helped();
            assertTrue("asked " + asked, asked < 1100);
            assertTrue("helped with " + helped + " of " + asked, helped > asked / 2);
            String tree = a.capture("{}");
            assertTrue(tree, tree.contains("\"truncated\":false"));
            for (int i = first - 1; i <= first + 12; i++) assertEquals("Row " + i, i >= first && i < first + 12, tree.contains("Row " + i + "\""));
            assertTrue("the tree as well", SlowApps.helped() > 500);
        }
    }

    /** Those who help can all be waiting for an app that hangs. That holds up nobody else. */
    @Test
    public void aLongPageIsReadWithoutHelpWhenAllAreHeldUp() throws Exception {
        String other = "com.example.other";
        Node stuck = Node.of(other, "android.widget.FrameLayout", 0, 0, 320, 480);
        for (int i = 0; i < 150; i++) stuck.add(Node.of(other, "android.widget.TextView", 0, 0, 320, 10));
        SlowApps.reallyTakes(other, SlowApps.NEVER);
        Thread held = new Thread(() -> Ask.children(stuck.info, 0, 150));
        held.start();
        for (int asked = 0, i = 0; (asked += SlowApps.asked(other)) < 4; i++) {
            assertTrue("asked " + asked, i < 5000);
            Thread.sleep(1);
        }
        SlowApps.helped();
        A11y a = new A11y();
        Node page = longPage(300, 100, 12);
        a.app("App", page);
        SlowApps.takes(APP, 1);
        List<String> seen = walked(page);
        seen.removeIf(s -> !s.contains("Row"));
        assertEquals(rows(100, 112), seen);
        int helped = SlowApps.helped();
        assertTrue("only the blocks came that way: " + helped, helped < 50);
        SlowApps.takes(other, 0);
        SlowApps.reset();
        held.join();
    }

    /** A live page puts new nodes in the place of old ones between two questions. Its texts are not missing for that. */
    @Test
    public void whatWasReplacedMeanwhileIsRead() throws Exception {
        A11y a = new A11y();
        Node page = page(), row = page.kids().get(0).kids().get(2), live = longPage(300, 100, 12), all = live.kids().get(0);
        a.app("App", page);
        SlowApps.replacesChildren(row.info);
        List<String> seen = walked(page);
        assertTrue(seen.toString(), seen.size() == 20 && seen.contains("android.widget.TextView Summary of 2"));
        SlowApps.replacesChildren(row.info);
        String tree = a.capture("{}");
        assertTrue(tree, tree.contains("Summary of 2"));

        a.clear().app("App", live);
        SlowApps.replacesChildren(all.kids().get(104).info);
        tree = a.capture("{}");
        assertTrue(tree, tree.contains("Row 104"));
    }

    /** What moves on a long page is noticed, and only that part of it is looked at. */
    @Test
    public void settlingLooksAtTheRowsInView() throws Exception {
        A11y a = new A11y();
        Node page = longPage(10_000, 7000, 12);
        a.app("App", page);
        SlowApps.startClock();
        try {
            a.service.clearCache();
            long at = android.os.SystemClock.uptimeMillis();
            boolean[] rests = {false};
            Thread slide = new Thread(() -> {
                android.graphics.Rect b = new android.graphics.Rect();
                for (int t = 0; t < 30; t++) {
                    android.os.SystemClock.sleep(20);
                    for (int i = 7000; i < 7012; i++) {
                        android.view.accessibility.AccessibilityNodeInfo row = page.kids().get(0).kids().get(i).info;
                        row.getBoundsInScreen(b);
                        b.offset(1, 0);
                        row.setBoundsInScreen(b);
                    }
                }
                rests[0] = true;
            });
            slide.start();
            SlowApps.takes(APP, 0);
            SlowApps.asked(APP);
            a.service.finishAction(new JSONObject(), a.service.snapshot(), at, new JSONObject("{\"return_tree\":false,\"settle\":\"normal\"}"));
            assertTrue("not before it rests", rests[0]);
            int asked = SlowApps.asked(APP);
            assertTrue("asked " + asked, asked < 8000);
        } finally {
            SlowApps.stopClock();
        }
    }

    @Test
    @Config(sdk = 28)
    public void olderAndroidIsAskedNodeByNode() throws Exception {
        A11y a = new A11y();
        Node page = page();
        a.app("App", page);
        SlowApps.takes(APP, 20);
        assertEquals(20, walked(page).size());
        assertEquals(19, SlowApps.asked(APP));
        assertFalse(SlowApps.blocks() > 0);
    }
}
