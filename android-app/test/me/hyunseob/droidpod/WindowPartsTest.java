package me.hyunseob.droidpod;

import java.util.Arrays;
import java.util.List;

final class WindowPartsTest {
    // Unfolded Galaxy Z Fold6 turned sideways, as Android lists the windows there.
    private static final int W = 2160, H = 1856;
    private static final WindowParts.Win BAR = win(1, WindowParts.Kind.OTHER, "com.android.systemui", 0, 0, W, 63);
    private static final WindowParts.Win HANDLE = win(2, WindowParts.Kind.DIVIDER, "com.android.systemui", 1017, 749, 1143, 959);
    private static final WindowParts.Win CLOCK = app(3, "com.clock", 0, 0, 1067, H);
    private static final WindowParts.Win WEB = app(4, "com.web", 1093, 0, W, H);
    private static final WindowParts.Win CLOCK_MENU = app(5, "com.clock", 542, 73, 1057, 325);
    private static final WindowParts.Win CLOCK_DIALOG = app(6, "com.clock", 113, 323, 953, 1448);
    private static final WindowParts.Win WEB_PROMPT = app(7, "com.android.permissioncontroller", 1200, 700, 2050, 1200);
    private static final WindowParts.Win POPUP_APP = app(8, "com.notes", 1200, 300, 1900, 1300);

    static void run() {
        halves();
        dialogs();
        popUpApp();
        overTheGap();
        overTheHomeScreen();
        threeApps();
        oneApp();
        absentWindows();
        goneParts();
        turnedOrDividedDifferently();
        unevenHalves();
        popUpInACorner();
        underTheShade();
        afterAFold();
    }

    private static WindowParts.Win win(int id, WindowParts.Kind kind, String pkg, int l, int t, int r, int b) {
        return new WindowParts.Win(id, kind, pkg, l, t, r, b);
    }

    private static WindowParts.Win app(int id, String pkg, int l, int t, int r, int b) {
        return win(id, WindowParts.Kind.APP, pkg, l, t, r, b);
    }

    private static WindowParts.Layout layout(WindowParts.Win... ws) {
        return layout(W, H, Arrays.asList(ws));
    }

    private static WindowParts.Layout layout(int w, int h, List<WindowParts.Win> ws) {
        return new WindowParts.Layout(ws, w, h, pkg -> !pkg.equals("com.android.permissioncontroller"));
    }

    private static void check(boolean want, WindowParts.Layout l, WindowParts.Win a, WindowParts.Win b, String what) {
        Check.eq(want, WindowParts.same(l, a, b), what);
        Check.eq(want, WindowParts.same(l, b, a), what + " (the other way round)");
    }

    private static void halves() {
        WindowParts.Layout l = layout(BAR, HANDLE, WEB, CLOCK);
        check(true, l, WEB, WEB, "a window is itself");
        check(false, l, WEB, CLOCK, "two halves");
        check(true, l, BAR, CLOCK, "the bars belong to everybody");
        check(true, l, win(9, WindowParts.Kind.OTHER, "com.keyboard", 0, 1100, W, H), WEB, "so does the keyboard");
        WindowParts.Layout noHandle = layout(BAR, WEB, CLOCK);
        check(false, noHandle, WEB, CLOCK, "two halves without a listed divider");
    }

    private static void dialogs() {
        // A menu takes the place of the window below it in the list.
        WindowParts.Layout menu = layout(BAR, HANDLE, CLOCK_MENU, WEB);
        check(false, menu, CLOCK_MENU, WEB, "a menu of the other half");
        check(true, menu, CLOCK_MENU, CLOCK, "a menu and the window it hides");
        WindowParts.Layout both = layout(BAR, HANDLE, CLOCK_DIALOG, WEB_PROMPT);
        check(false, both, CLOCK_DIALOG, WEB_PROMPT, "a dialog in each half");
        check(true, both, WEB_PROMPT, WEB, "a prompt of Android belongs to the app that brought it up");
        WindowParts.Layout above = layout(BAR, HANDLE, CLOCK_MENU, WEB, CLOCK);
        check(true, above, CLOCK_MENU, CLOCK, "a drop-down above its own window");
        check(false, above, CLOCK_MENU, WEB, "a drop-down of the other half");
    }

    private static void popUpApp() {
        WindowParts.Layout l = layout(BAR, POPUP_APP, HANDLE, WEB, CLOCK);
        check(false, l, POPUP_APP, WEB, "an app in a pop-up window is apart from the half below");
        check(false, l, POPUP_APP, CLOCK, "and from the other half");
        check(true, l, POPUP_APP, app(10, "com.notes", 1300, 500, 1800, 900), "but its own dialog is not");
    }

    /** The middle of the screen is where a pop-up window opens, and between two halves there is no app window. */
    private static void overTheGap() {
        WindowParts.Win popUp = app(8, "com.notes", 680, 300, 1480, 1500);
        WindowParts.Layout l = layout(BAR, popUp, HANDLE, WEB, CLOCK);
        check(false, l, popUp, WEB, "a pop-up window over the gap and the right half");
        check(false, l, popUp, CLOCK, "and the left half");
        check(true, l, popUp, app(10, "com.notes", 800, 500, 1300, 900), "its own dialog");
        for (WindowParts.Win own : new WindowParts.Win[] {CLOCK, WEB}) {
            WindowParts.Win dialog = app(9, own.pkg, 680, 700, 1480, 1200), other = own == CLOCK ? WEB : CLOCK;
            WindowParts.Layout d = layout(BAR, dialog, HANDLE, WEB, CLOCK);
            check(true, d, dialog, own, "a dialog of " + own.pkg + " over the gap");
            check(false, d, dialog, other, "and " + other.pkg);
        }
        WindowParts.Win prompt = app(7, "com.android.permissioncontroller", 680, 700, 1480, 1200);
        WindowParts.Layout p = layout(BAR, prompt, HANDLE, WEB, CLOCK);
        Check.that(WindowParts.same(p, prompt, WEB) || WindowParts.same(p, prompt, CLOCK), "a prompt of Android belongs to a half");
        // With three apps the middle of the screen is on both dividers.
        WindowParts.Win cross = win(11, WindowParts.Kind.DIVIDER, "com.android.systemui", 1520, 865, 1730, 991);
        WindowParts.Win upper = app(12, "com.upper", 1093, 0, W, 915), lower = app(13, "com.lower", 1093, 941, W, H);
        WindowParts.Win middle = app(8, "com.notes", 680, 428, 1480, 1428), low = app(8, "com.notes", 1200, 500, 2000, 1356);
        for (WindowParts.Win half : new WindowParts.Win[] {upper, lower, CLOCK}) {
            check(false, layout(BAR, middle, HANDLE, cross, upper, lower, CLOCK), middle, half, "a pop-up window in the middle and " + half.pkg);
            check(false, layout(BAR, low, HANDLE, cross, upper, lower, CLOCK), low, half, "one between the quarters and " + half.pkg);
        }
        // The dialog of an app whose window is not listed then lies in its half, close to the other one.
        WindowParts.Win tip = app(9, "com.clock", 1040, 500, 1066, 560);
        check(true, layout(BAR, tip, HANDLE, WEB), tip, CLOCK, "a tip at the edge of its half");
    }

    /** Pop-up windows as large as a half have no divider between them, and the home screen lies behind all of them. */
    private static void overTheHomeScreen() {
        WindowParts.Win home = app(20, "com.home", 0, 0, W, H);
        WindowParts.Win left = app(21, "com.shop", 0, 0, 1067, H), upper = app(22, "com.web", 1093, 0, W, 915), lower = app(23, "com.clock", 1093, 941, W, H);
        WindowParts.Layout l = layout(BAR, left, upper, lower, home);
        check(false, l, left, upper, "two pop-up windows side by side");
        check(false, l, upper, lower, "and one above the other");
        check(false, layout(BAR, left, app(24, "com.shop", 1093, 0, W, H), home), left, app(24, "com.shop", 1093, 0, W, H), "two windows of one app");
        WindowParts.Win dialog = app(25, "com.shop", 200, 700, 900, 1100);
        WindowParts.Layout d = layout(BAR, dialog, left, upper, lower, home);
        check(true, d, dialog, left, "a dialog and its app");
        check(false, d, dialog, upper, "and another app");
        // What comes up from below in an app is still a part of it, whoever draws it.
        WindowParts.Win picker = app(26, "com.gallery", 0, 900, W, H), shop = app(27, "com.shop", 0, 0, W, H);
        check(true, layout(BAR, picker, shop), picker, shop, "a sheet of another app over the app that opened it");
    }

    private static void threeApps() {
        // A half on the left, two quarters on the right; the second handle sits in the right half.
        WindowParts.Win cross = win(11, WindowParts.Kind.DIVIDER, "com.android.systemui", 1520, 865, 1730, 991);
        WindowParts.Win upper = app(12, "com.upper", 1093, 0, W, 915), lower = app(13, "com.lower", 1093, 941, W, H);
        WindowParts.Layout l = layout(BAR, HANDLE, cross, upper, lower, CLOCK);
        check(false, l, upper, lower, "two quarters");
        check(false, l, upper, CLOCK, "a quarter and the half");
        WindowParts.Win lowDialog = app(14, "com.lower", 1300, 1100, 1900, 1600), clockLow = app(15, "com.clock", 200, 1200, 900, 1700);
        WindowParts.Layout hidden = layout(BAR, HANDLE, cross, lowDialog, clockLow, upper);
        check(false, hidden, lowDialog, upper, "a dialog in the lower quarter");
        check(true, hidden, clockLow, CLOCK, "the second divider does not cut the half in two");
        WindowParts parts = new WindowParts();
        Check.that(parts.absent(hidden, null, "right", null) == null, "right may be either quarter");
        check(true, hidden, parts.absent(hidden, null, "bottom_right", null), lowDialog, "the quarter by name");
        check(true, hidden, parts.absent(hidden, null, "left", null), clockLow, "the half by name");
    }

    private static void oneApp() {
        WindowParts.Win full = app(20, "com.shop", 0, 0, W, H), sheet = app(21, "com.shop", 0, 900, W, H);
        check(true, layout(BAR, sheet, full), sheet, full, "a bottom sheet and its app");
        check(true, layout(BAR, sheet), sheet, app(22, "com.shop", 700, 700, 1400, 1100), "two dialogs of one app");
        check(false, layout(BAR, POPUP_APP, full), POPUP_APP, full, "a pop-up window over one app");
        Check.that(new WindowParts().absent(layout(BAR, full), null, "left", null) == null, "no left half without a split");
    }

    /** Once an app has the whole screen, whoever used the other half of the split holds nothing of it. */
    private static void goneParts() {
        WindowParts parts = new WindowParts();
        WindowParts.Win full = app(4, "com.web", 0, 0, W, H), shop = app(20, "com.shop", 0, 0, W, H);
        for (WindowParts.Win w : new WindowParts.Win[] {CLOCK, shop}) parts.saw(w, W, H);
        WindowParts.Layout l = layout(BAR, full);
        for (String slot : new String[] {"left", "right", "top_left", "bottom"}) {
            Check.that(!parts.mayBeIn(l, full, null, slot, null), slot + " is gone when one app fills the screen");
        }
        Check.that(!parts.mayBeIn(l, full, 3, null, null), "a closed half by its id");
        Check.that(!parts.mayBeIn(l, full, null, null, "com.clock"), "a closed half by its package");
        Check.that(parts.mayBeIn(l, full, 999, null, null), "nothing is known about it");
        Check.that(!parts.mayBeIn(l, full, null, null, "com.unknown"), "another app than the one that fills the screen");
        Check.that(parts.mayBeIn(l, full, null, "full", null) && parts.mayBeIn(l, full, null, "floating", null),
                "names that are no part of a split");
        Check.that(parts.mayBeIn(l, full, 20, null, null), "an app that filled the screen may come back from under a prompt");
        Check.that(parts.mayBeIn(l, app(30, "com.clock", 0, 0, W, H), 3, null, null), "the same app in a window of its own");
        WindowParts.Win sheet = app(31, "com.web", 600, 700, 1500, 1300);
        Check.that(parts.mayBeIn(layout(BAR, sheet), sheet, 3, null, null), "a dialog says nothing about what is below it");
        // Still split: only the own half is in question.
        WindowParts.Layout split = layout(BAR, HANDLE, CLOCK_DIALOG, WEB);
        Check.that(!parts.mayBeIn(split, WEB, 3, null, null) && parts.mayBeIn(split, CLOCK_DIALOG, 3, null, null),
                "a half with a dialog in place of its window");
        // The lower quarter closed and the upper one took all of the half.
        parts.saw(app(13, "com.lower", 1093, 941, W, H), W, H);
        Check.that(!parts.mayBeIn(split, WEB, 13, null, null) && !parts.mayBeIn(split, WEB, null, "bottom_right", null),
                "a closed quarter");
    }

    private static void mayBe(boolean want, WindowParts.Layout l, WindowParts.Win own, String slot, String pkg) {
        Check.eq(want, new WindowParts().mayBeIn(l, own, null, slot, pkg), slot + " " + pkg + " for " + own.pkg);
    }

    /** What another client held under a name that this split does not have is nowhere, unless its app is named too. */
    private static void turnedOrDividedDifferently() {
        WindowParts.Layout l = layout(BAR, HANDLE, WEB, CLOCK);
        for (WindowParts.Win own : new WindowParts.Win[] {WEB, CLOCK}) {
            for (String slot : new String[] {"top", "bottom", "top_left", "top_right", "bottom_left", "bottom_right"}) mayBe(false, l, own, slot, null);
        }
        mayBe(true, l, WEB, "bottom", "com.web");
        mayBe(false, l, CLOCK, "bottom", "com.web");
        mayBe(false, l, WEB, "bottom", "com.closed");
        mayBe(true, layout(BAR, HANDLE, CLOCK_DIALOG, WEB), CLOCK_DIALOG, "top", "com.clock");
        mayBe(true, l, BAR, "bottom", null);

        // The other way round: side by side before, one above the other now.
        WindowParts.Win across = win(2, WindowParts.Kind.DIVIDER, "com.android.systemui", 823, 1017, 1033, 1143);
        WindowParts.Win above = app(30, "com.clock", 0, 0, H, 1067), below = app(31, "com.web", 0, 1093, H, W);
        WindowParts.Layout stacked = layout(H, W, Arrays.asList(across, above, below));
        for (String slot : new String[] {"left", "right"}) {
            mayBe(false, stacked, above, slot, null);
            mayBe(false, stacked, below, slot, null);
        }
        mayBe(true, stacked, below, "right", "com.web");

        // A third app cut the right half in two: what was held there may be either of them, but not the left half.
        WindowParts.Win cross = win(11, WindowParts.Kind.DIVIDER, "com.android.systemui", 1520, 865, 1730, 991);
        WindowParts.Win upper = app(12, "com.upper", 1093, 0, W, 915), lower = app(13, "com.lower", 1093, 941, W, H);
        WindowParts.Win lowDialog = app(14, "com.lower", 1300, 1100, 1900, 1600);
        WindowParts.Layout three = layout(BAR, HANDLE, cross, upper, lower, CLOCK);
        mayBe(true, three, upper, "right", null);
        mayBe(true, three, lower, "right", null);
        mayBe(true, layout(BAR, HANDLE, cross, upper, lowDialog, CLOCK), lowDialog, "right", null);
        mayBe(false, three, CLOCK, "right", null);
        mayBe(true, three, upper, "right", "com.upper");
        mayBe(false, three, lower, "right", "com.upper");
        for (WindowParts.Win own : new WindowParts.Win[] {upper, lower, CLOCK}) {
            for (String slot : new String[] {"top", "bottom", "top_left", "bottom_left"}) mayBe(false, three, own, slot, null);
        }
        WindowParts.Win popUp = app(8, "com.notes", 1200, 300, 1900, 1300);
        mayBe(false, layout(BAR, popUp, HANDLE, cross, upper, lower, CLOCK), popUp, "right", null);
    }

    /** At 80:20 the middle of the right half of the screen is not in the right app. */
    private static void unevenHalves() {
        for (int percent : new int[] {20, 70, 75, 80, 87, 90}) {
            int x = W * percent / 100;
            WindowParts.Win handle = win(2, WindowParts.Kind.DIVIDER, "com.android.systemui", x - 63, 749, x + 63, 959);
            WindowParts.Win left = app(3, "com.clock", 0, 0, x - 13, H), right = app(4, "com.web", x + 13, 0, W, H);
            WindowParts.Layout l = layout(BAR, handle, left, right), shade = layout(BAR, left, right);
            check(false, l, left, right, percent + "% and the rest");
            check(false, shade, left, right, percent + "% and the rest under the shade");
            mayBe(false, l, left, "right", null);
            mayBe(false, l, right, "left", null);
            mayBe(true, l, right, "right", null);
            if (percent < 88) mayBe(true, l, left, "left", null); // from there on it is "full", and the call finds it by the divider
        }
    }

    /** An app in a pop-up window that is pulled into the corner of a half is no part of that half; a sheet of its app is. */
    private static void popUpInACorner() {
        WindowParts.Win popUp = app(8, "com.notes", 1093, 0, W, 900), sheet = app(9, "com.web", 1093, 900, W, H);
        check(false, layout(BAR, popUp, HANDLE, WEB, CLOCK), popUp, WEB, "a pop-up window in the corner of the half");
        check(false, layout(BAR, popUp, HANDLE, WEB, CLOCK), popUp, CLOCK, "and the other half");
        check(true, layout(BAR, sheet, HANDLE, WEB, CLOCK), sheet, WEB, "a sheet in its half");
        // The keyboard has moved both apps up.
        WindowParts.Win across = win(2, WindowParts.Kind.DIVIDER, "com.android.systemui", 379, 160, 589, 286);
        WindowParts.Win above = app(30, "com.clock", 0, -489, 968, 210), below = app(31, "com.web", 0, 236, 968, 1887), over = app(32, "com.notes", 200, 500, 800, 1200);
        WindowParts.Layout moved = layout(968, 2376, Arrays.asList(over, across, below, above));
        check(false, moved, above, below, "one above the other");
        check(false, moved, over, below, "a pop-up window over the lower one");
    }

    /** The shade fills the screen as a window; Android lists neither the divider nor all of the apps under it. */
    private static void underTheShade() {
        WindowParts parts = new WindowParts();
        parts.saw(CLOCK, W, H);
        parts.saw(WEB, W, H);
        WindowParts.Layout l = layout(win(40, WindowParts.Kind.OTHER, "com.android.systemui", 0, 0, W, H), CLOCK);
        check(false, l, CLOCK, WEB, "the halves stay apart under the shade");
        Check.that(!parts.mayBeIn(l, CLOCK, 4, null, null) && !parts.mayBeIn(l, CLOCK, null, null, "com.web"),
                "a hidden half by its id and its package");
        for (String slot : new String[] {"right", "top_right", "bottom_right"}) {
            Check.that(!parts.mayBeIn(l, CLOCK, null, slot, null), slot + " is not the left half, hidden or not");
        }
        for (String slot : new String[] {"left", "top", "bottom", "full", "floating"}) {
            Check.that(parts.mayBeIn(l, CLOCK, null, slot, null), slot + " may be in the left half");
        }
        Check.that(parts.mayBeIn(l, CLOCK, 999, null, null), "a hidden window nobody has seen");
        WindowParts.Layout dialog = layout(CLOCK_DIALOG);
        Check.that(parts.mayBeIn(dialog, CLOCK_DIALOG, 3, null, null), "a dialog and the window it hides");
    }

    /** A fold or a turn forgets where windows were, but not whose they are. */
    private static void afterAFold() {
        for (int[] now : new int[][] {{968, 2376}, {W, H}, {H, W}}) {
            WindowParts parts = new WindowParts();
            for (WindowParts.Win w : new WindowParts.Win[] {CLOCK, app(20, "com.shop", 1093, 0, W, H)}) parts.saw(w, W, H);
            WindowParts.Win shop = app(20, "com.shop", 0, 0, now[0], now[1]);
            WindowParts.Layout l = layout(now[0], now[1], Arrays.asList(BAR, shop));
            parts.saw(shop, now[0], now[1]);
            String at = " on " + now[0] + "x" + now[1];
            Check.that(!parts.mayBeIn(l, shop, null, null, "com.clock"), "the other app of the split" + at);
            Check.that(!parts.mayBeIn(l, shop, 3, null, null), "its window by the id" + at);
            Check.that(!parts.mayBeIn(l, shop, null, "left", null), "its half" + at);
            Check.that(parts.mayBeIn(l, shop, 999, null, null), "an id nobody has seen" + at);
            WindowParts.Win again = app(60, "com.shop", 0, 0, now[0], now[1]);
            Check.that(parts.mayBeIn(layout(now[0], now[1], Arrays.asList(BAR, again)), again, 20, null, null),
                    "another window of the same app" + at);
            if (now[0] == W && now[1] == H) continue; // the place of the clock is known here
            WindowParts.Win prompt = app(61, "com.android.permissioncontroller", 0, 0, now[0], now[1]);
            Check.that(parts.mayBeIn(layout(now[0], now[1], Arrays.asList(BAR, prompt)), prompt, null, null, "com.clock"),
                    "a prompt that the other app may have brought up" + at);
            WindowParts.Win box = app(62, "com.shop", 100, 700, 800, 1300);
            Check.that(parts.mayBeIn(layout(now[0], now[1], Arrays.asList(BAR, box)), box, null, null, "com.clock"),
                    "a dialog says nothing about what is below it" + at);
        }
    }

    private static void absentWindows() {
        WindowParts parts = new WindowParts();
        WindowParts.Layout l = layout(BAR, HANDLE, CLOCK_DIALOG, WEB);
        Check.that(parts.absent(l, 3, null, null) == null, "an id nobody has seen");
        parts.saw(CLOCK, W, H);
        parts.saw(BAR, W, H);
        check(true, l, parts.absent(l, 3, null, null), CLOCK_DIALOG, "a closed window is where it was");
        check(false, l, parts.absent(l, null, null, "com.clock"), WEB, "also by its package");
        Check.that(parts.absent(l, null, null, "com.android.systemui") == null, "only app windows are remembered");
        check(false, l, parts.absent(l, null, "right", null), CLOCK_DIALOG, "a half by name");
        Check.that(parts.absent(l, null, "floating", null) == null && parts.absent(l, null, "top", null) == null,
                "names that say no place in this split");
        Check.that(parts.absent(layout(H, W, l.windows), 3, null, null) == null, "another screen size says nothing");
        for (int i = 100; i < 170; i++) parts.saw(app(i, "com.many", 0, 0, 1067, H), W, H);
        Check.that(parts.absent(l, 3, null, null) == null && parts.absent(l, 169, null, null) != null, "the oldest go first");
        parts.saw(CLOCK, 968, 2376);
        Check.that(parts.absent(layout(968, 2376, l.windows), 169, null, null) == null, "folding forgets the places");
    }
}
