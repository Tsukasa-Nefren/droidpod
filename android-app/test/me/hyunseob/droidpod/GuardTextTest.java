package me.hyunseob.droidpod;

import java.util.HashSet;
import java.util.Set;

final class GuardTextTest {
    static void run() {
        Check.eq("deposit 50,000 won", GuardText.normalize("  Deposit\n50,000\u00a0won "), "normalize");
        Check.eq("", GuardText.normalize(null), "normalize(null)");

        Set<String> hidden = new HashSet<>();
        GuardText.add(hidden, "Toss");
        GuardText.add(hidden, "Deposit 50,000 won from Kim");
        GuardText.add(hidden, "Your code is 482913\nDo not share it with anyone");
        GuardText.add(hidden, "\uc785\uae08 \uc54c\ub9bc");
        GuardText.add(hidden, null);
        GuardText.add(hidden, "x");

        String[] shown = {
            "Toss", "toss", " TOSS ",
            "Deposit 50,000 won from Kim",
            "deposit  50,000 won\nfrom kim",
            "Toss \u00b7 Deposit 50,000 won from Kim \u00b7 now",
            "50,000 won",
            "Your code is 482913",
            "Do not share it with anyone",
            "482913",
            "\uc785\uae08 \uc54c\ub9bc",
        };
        for (String s : shown) Check.that(GuardText.matches(s, hidden), "must be hidden: " + s);

        String[] other = {
            null, "", "x", "Wi-Fi", "Clear all", "Kim", "won", "code", "Tossing a coin",
            "Bluetooth", "Manage", "No notifications", "\uc54c\ub9bc",
        };
        for (String s : other) Check.that(!GuardText.matches(s, hidden), "must stay: " + s);

        Check.that(!GuardText.matches("Toss", new HashSet<String>()), "nothing is hidden while no protected app has a notification");
        Check.that(!GuardText.matches("Toss", null), "null set hides nothing");
        Check.that(GuardText.freeze(new HashSet<String>()).isEmpty(), "freeze of nothing is empty");

        long screen = 1080L * 2400L;
        Check.that(GuardText.isPreviewSized(700L * 1500L, screen), "a recents card is a preview");
        Check.that(GuardText.isPreviewSized(1000L * 500L, screen), "a wide widget is a preview");
        Check.that(!GuardText.isPreviewSized(220L * 260L, screen), "an icon with its label is not a preview");
        Check.that(!GuardText.isPreviewSized(100, 0), "an unknown screen size matches nothing");

        for (String s : new String[] {"pay", "pay checkout", "work pay", "news, pay", "repay pay"}) {
            Check.that(GuardText.holdsName(s, "pay"), "names the app: " + s);
        }
        for (String s : new String[] {"", "payroll", "repay", "pays pay2", "\uc785pay"}) {
            Check.that(!GuardText.holdsName(s, "pay"), "is another word: " + s);
        }
        // {shown, name, own}: another DroidPod's name may be a part of this one's.
        Check.that(!GuardText.holdsName("droidpod fold6", "droidpod", "droidpod fold6"), "this app's own card");
        for (String[] s : new String[][] {
                {"droidpod fold6 and droidpod", "droidpod", "droidpod fold6"}, {"droidpod", "droidpod", "droidpod fold6"},
                {"work droidpod fold6", "droidpod fold6", "droidpod"}, {"droidpod", "droidpod", "droidpod"},
                {"pay checkout", "pay", ""}}) {
            Check.that(GuardText.holdsName(s[0], s[1], s[2]), "another app's card: " + s[0]);
        }

        for (String id : new String[] {"task", "task_view_single", "snapshot", "bottomright_snapshot"}) {
            Check.that(GuardText.isRecentsCard("com.android.launcher3:id/" + id), "is a card: " + id);
        }
        for (String id : new String[] {"", "com.android.launcher3:id/taskbar_view", "com.android.launcher3:id/icon"}) {
            Check.that(!GuardText.isRecentsCard(id), "is no card: " + id);
        }

        Check.that(GuardText.isIconSized(56, 70, 2.75f), "a status bar icon is an icon");
        Check.that(GuardText.isIconSized(132, 132, 2.75f), "up to 48 dp");
        Check.that(!GuardText.isIconSized(133, 60, 2.75f), "too wide for an icon");
        Check.that(!GuardText.isIconSized(60, 133, 2.75f), "too tall for an icon");
    }
}
