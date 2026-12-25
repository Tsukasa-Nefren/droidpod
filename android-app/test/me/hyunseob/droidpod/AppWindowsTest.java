package me.hyunseob.droidpod;

import java.util.Arrays;

final class AppWindowsTest {
    private static final AppWindows.Win NOTES = win(1, "com.notes", 0, 1000), PHONE = win(2, "com.phone", 1040, 2040);
    private static final AppWindows.Win NOTES_BELOW = win(1, "com.notes", 1040, 2040), PHONE_ABOVE = win(2, "com.phone", 0, 1000);
    private static final AppWindows.Win CALL = win(3, "com.call", 0, 2040);

    static void run() {
        whatLiesThere();
        ownPixels();
        whoseDoing();
        twoClients();
        otherAppAtAPlace();
    }

    private static AppWindows.Win win(int id, String app, int top, int bottom) {
        return new AppWindows.Win(id, app, 0, top, 1800, bottom);
    }

    private static String list(AppWindows.Win... ws) {
        return AppWindows.list(Arrays.asList(ws));
    }

    private static String at(AppWindows w, String seen, int y, long now, AppWindows.Win... ws) {
        return w.change(seen, Arrays.asList(ws), 900, y, -1, "a", now);
    }

    private static void whatLiesThere() {
        AppWindows w = new AppWindows();
        String both = list(NOTES, PHONE);
        Check.eq(null, at(w, both, 500, 0, NOTES, PHONE), "as before");
        Check.eq(null, at(w, both, 500, 0, PHONE, NOTES), "the front one changed, the place did not");
        Check.eq(AppWindows.OTHER_APP, at(w, both, 500, 0, PHONE_ABOVE, NOTES_BELOW), "swapped halves");
        Check.eq(AppWindows.OTHER_APP, at(w, both, 500, 0, CALL, NOTES, PHONE), "a call over both");
        Check.eq(null, at(w, both, 1020, 0, PHONE_ABOVE, NOTES_BELOW), "between them");
        Check.eq(null, at(w, both, 500, 0, PHONE), "nothing there now");
        Check.eq(null, at(w, "", 500, 0, PHONE), "nothing there before");
        Check.eq(AppWindows.MOVED, at(w, both, 500, 0, win(1, "com.notes", 0, 1400), win(2, "com.phone", 1440, 2040)), "the divider moved");
        Check.eq(AppWindows.OTHER_APP, at(w, both, 1200, 0, win(1, "com.notes", 0, 1400), win(2, "com.phone", 1440, 2040)), "and passed the point");
        Check.eq(null, at(w, both, 500, 0, win(7, "com.notes", 0, 1000), PHONE), "its next page");
        Check.eq(null, at(w, both, 500, 0, win(7, "com.notes", 300, 700), NOTES, PHONE), "its dialog");
        Check.eq(null, at(w, list(win(7, "com.notes", 300, 700), NOTES), 500, 0, NOTES), "its dialog closed");
        Check.eq(AppWindows.MOVED, at(w, list(win(1, "com.web", 0, 1000), win(2, "com.web", 1040, 2040)), 500, 0,
                win(2, "com.web", 0, 1000), win(1, "com.web", 1040, 2040)), "two windows of one app swapped");
        Check.eq(AppWindows.OTHER_APP, at(w, both, 500, 0, win(9, "", 0, 2040)), "a new window that shows nothing yet");
        Check.eq(null, at(w, list(win(9, "", 0, 2040)), 500, 0, NOTES), "nobody knew what was there");
        Check.eq(null, at(w, "nonsense;1,2", 500, 0, NOTES), "an unreadable list");
    }

    private static void otherAppAtAPlace() {
        AppWindows w = new AppWindows();
        String both = list(NOTES, PHONE);
        Check.eq(false, w.isOther(both, NOTES, "a", 0), "as before");
        Check.eq(true, w.isOther(both, PHONE_ABOVE, "a", 0), "swapped halves");
        Check.eq(false, w.isOther(both, win(7, "com.notes", 0, 1000), "a", 0), "its next page");
        Check.eq(false, w.isOther(both, win(7, "com.notes", 0, 2040), "a", 0), "it fills the screen now");
        Check.eq(false, w.isOther("", PHONE_ABOVE, "a", 0), "told of nothing");
        Check.eq(false, w.isOther(list(win(9, "", 0, 1000)), NOTES, "a", 0), "nobody knew what was there");
        w.ends(w.begins("a", null, 1000), true, 1100);
        w.changed(3, 1500);
        Check.eq(false, w.isOther("~" + both, CALL, "a", 2000), "what its input opened");
        Check.eq(true, w.isOther("~" + both, CALL, "b", 2000), "not that of another client");
        Check.eq(true, w.isOther(both, CALL, "a", 2000), "it was shown the app from before");
    }

    private static void ownPixels() {
        AppWindows w = new AppWindows();
        String both = list(NOTES, PHONE);
        Check.eq(null, w.change(both, Arrays.asList(PHONE_ABOVE, NOTES_BELOW), 900, 1500, 1, "a", 0), "moved as it is");
        Check.eq(AppWindows.MOVED, w.change(both, Arrays.asList(win(1, "com.notes", 0, 1400)), 900, 500, 1, "a", 0), "laid out anew");
        Check.eq(null, w.change(both, Arrays.asList(CALL), 900, 500, 3, "a", 0), "named without having seen it");
    }

    private static void whoseDoing() {
        AppWindows w = new AppWindows();
        w.ends(w.begins("a", null, 1000), true, 1100);
        String shown = list(NOTES, PHONE), unseen = "~" + shown;
        w.changed(3, 1800);
        Check.eq(null, at(w, unseen, 500, 60000, CALL), "what its input opened");
        Check.eq(AppWindows.OTHER_APP, at(w, shown, 500, 1800, CALL), "it was shown the app from before");
        w.changed(3, 1100 + AppWindows.OPENS_MS + 1);
        Check.eq(AppWindows.OTHER_APP, at(w, unseen, 500, 60000, CALL), "opened long after its input");
        w.changed(1, 1500);
        w.changed(2, 1500);
        Check.eq(AppWindows.OTHER_APP, at(w, unseen, 500, 1600, PHONE_ABOVE, NOTES_BELOW), "no input swaps two apps");
        Check.eq(null, at(w, unseen, 500, 1600, win(1, "com.notes", 100, 1100), PHONE), "the keyboard it opened moved its window");
        // It closed what lay there. Android's report of that may still be on its way.
        AppWindows back = new AppWindows();
        AppWindows.Input key = back.begins("a", null, 1000);
        back.ends(key, true, 1050);
        String over = "~" + list(CALL, NOTES);
        Check.eq(null, at(back, over, 500, 1100, NOTES), "right after back");
        back.changed(3, 1200);
        Check.eq(null, at(back, over, 500, 60000, NOTES), "long after back");
        // What somebody else opens there later is not what the client's back uncovered.
        back.changed(5, 50000);
        Check.eq(AppWindows.OTHER_APP, at(back, over, 500, 60000, win(5, "com.bank", 0, 2040), NOTES), "another app opened long after back");
        // A refused input did nothing, and the call that asks has not done anything yet.
        AppWindows none = new AppWindows();
        none.ends(none.begins("a", null, 1000), false, 1050);
        none.begins("a", null, 1200);
        Check.eq(AppWindows.OTHER_APP, at(none, unseen, 500, 1300, CALL), "after a refused input");
    }

    private static void twoClients() {
        String unseen = "~" + list(NOTES, PHONE);
        AppWindows.Win opened = win(3, "com.maps", 0, 1000);
        for (boolean running : new boolean[] {false, true}) {
            AppWindows w = new AppWindows();
            w.ends(w.begins("a", NOTES, 1000), true, 1100);
            AppWindows.Input other = w.begins("b", null, 1200);
            if (!running) w.ends(other, true, 1300);
            w.changed(3, 1500);
            Check.eq(AppWindows.OTHER_APP, at(w, unseen, 500, 2000, opened, PHONE), "the other client opened it");
            AppWindows beside = new AppWindows();
            beside.ends(beside.begins("a", NOTES, 1000), true, 1100);
            other = beside.begins("b", PHONE, 1200);
            if (!running) beside.ends(other, true, 1300);
            beside.changed(3, 1500);
            Check.eq(null, at(beside, unseen, 500, 2000, opened, PHONE), "the other client works in the other half");
        }
    }
}
