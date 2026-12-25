package me.hyunseob.droidpod;

import java.util.Arrays;

final class EditorTextTest {
    static void run() {
        words();
        sameField();
        shows();
        place();
        isAll();
    }

    private static void isAll() {
        String old = "The rooms are booked, the food is ordered and the invitations went out on Monday. See you there, and bring a friend along.";
        Check.that(EditorText.isAll("Hi\nsee you", "Hi\n\nsee  you\n", "Old"), "blank lines and spaces may be missing");
        Check.that(EditorText.isAll("Hi\nsee\nyou", "Hi\nsee you", "Old"), "a line may be folded");
        Check.that(!EditorText.isAll("Hisee you", "Hi\nsee you", "Old") && !EditorText.isAll("Hi see you", "Hi\nsee you", "Old"), "a line break is lost");
        Check.that(!EditorText.isAll("Hi", "Hi\nsee you", "Old"), "a part is missing");
        Check.that(EditorText.isAll("", "", "Old") && !EditorText.isAll("Old", "", "Old"), "emptied");
        Check.that(EditorText.isAll(old, "Dear Anna,\n" + old, "Other"), "an editor for code shows the end");
        Check.that(!EditorText.isAll(old, "Dear Anna,\n" + old, old), "only the old text is there");
        Check.that(!EditorText.isAll(old.replace("Monday. ", "Monday."), "Dear Anna,\n" + old.replace("Monday. ", "Monday.\n"), "Other"), "a line break is lost in the end");
    }

    private static void words() {
        Check.eq("[A,  brand,  new,  note.]", EditorText.words("A brand new note.").toString(), "a word at a time");
        Check.eq(Arrays.asList(" And", "\n\nTwo", "  three\n").toString(),
                EditorText.words(" And\n\nTwo  three\n").toString().replace("three, \n", "three\n"), "the space goes with the next word");
        Check.eq("[]", EditorText.words("").toString(), "nothing");
        // Korean and Japanese run on without spaces, and an emoji is one piece.
        String[] texts = {"가나다라마바사아자차카타파하".repeat(5), "👨‍👩‍👧‍👦".repeat(9), "a\n\n\nb   c\t", "x".repeat(41)};
        for (String s : texts) {
            Check.eq(s, String.join("", EditorText.words(s)), "nothing is lost");
            for (String w : EditorText.words(s)) {
                Check.that(w.length() <= 40, "no long piece: " + w.length());
                Check.that(!Character.isLowSurrogate(w.charAt(0)) && w.charAt(0) != 0x200d, "no half of a character");
            }
        }
    }

    private static void sameField() {
        String draft = "Dear Anna,\n\nthe meeting moves  to Monday.\n\n- Rooms\n- Food\n\nBen";
        String shown = "Dear Anna,\nthe meeting moves to Monday.\nRooms\nFood\nBen";
        Check.that(EditorText.sameField(shown, draft, false), "blank lines, spaces and marks may be missing");
        Check.that(EditorText.sameField("1. Milk 2. Eggs", "Milk\n\nEggs", false), "so may a list's numbers");
        Check.that(!EditorText.sameField(shown, "The meeting", false), "the subject is another field");
        Check.that(!EditorText.sameField("Lunch on Friday", "Lunch", false), "also when the text begins like it");
        Check.that(!EditorText.sameField("Lunch", "", false) && !EditorText.sameField("", "Lunch", false), "an empty field is another one");
        Check.that(EditorText.sameField("", "\n", false), "both empty");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 300; i++) sb.append("Line number ").append(Integer.toString(i, 36)).append(" of the note. ");
        String all = sb.toString(), start = all.substring(0, 2000), end = all.substring(all.length() - 3000);
        Check.that(EditorText.sameField(start, all, false) && EditorText.sameField(all, end, false), "a part of it");
        Check.that(!EditorText.sameField(start, "x".repeat(5000), false), "a long text without a common part");
        Check.that(EditorText.sameField(start, "x".repeat(5000), true), "unless both are cut");
    }

    private static void shows() {
        String before = "Dear Anna,\n\nthe meeting moves.", around = EditorText.around(before, "\n\nSee you there.", "");
        Check.that(EditorText.shows("Dear Anna,\nthe meeting moves.\nSee you there.\n", around), "spaces do not count");
        Check.that(!EditorText.shows("Dear Anna,\nthe meeting moves.", around), "nothing arrived");
        Check.that(!EditorText.shows("See you there.", around), "the old text is gone");
        Check.that(!EditorText.shows("Dear Anna, See you there. the meeting moves.", around), "at another place");
        around = EditorText.around("Dear Anna,\n\nthe meeting ", "", " today.");
        Check.that(EditorText.shows("Dear Anna,\nthe meeting  today.", around), "a part is gone");
        Check.that(!EditorText.shows("Dear Anna,\nthe meeting moves today.", around), "it is still there");
        String text = "0123456789".repeat(100) + "end";
        around = EditorText.around("old", text, "");
        Check.that(EditorText.shows(text.substring(850), around) && EditorText.shows(text.substring(900), around), "only the last lines are on screen");
        Check.that(!EditorText.shows("end", around), "too little to tell");
        // A line of dashes shows ten more of them before they are typed.
        String line = "-".repeat(60), more = "-".repeat(10);
        around = EditorText.around(line, more, "");
        Check.that(EditorText.shows(line, around) && !EditorText.shows(line, around, line + "\n"), "nothing changed");
        Check.that(EditorText.shows(line + more, around, line) && EditorText.shows(line, around, null), "it grew, or was not to change");
    }

    private static void place() {
        String before = "Dear Anna,\n\n", text = "see you there.", after = "\n--\nBen", around = EditorText.around(before, text, after);
        Check.eq(before.length(), EditorText.place(before + text + after, around, text, after), "where the text begins");
        Check.eq("Dear Anna,\n".length(), EditorText.place("Dear Anna,\nsee you there.\n--\nBen", around, text, after), "also when a blank line is not shown");
        Check.eq(-1, EditorText.place(before + after, around, text, after), "it is not there");
        around = EditorText.around("", "abc", "");
        Check.eq(0, EditorText.place("abc", around, "abc", ""), "the only text");
        // The text behind the cursor is only compared for a part of it.
        String rest = "0123456789".repeat(100);
        Check.eq(4, EditorText.place("one two" + rest, EditorText.around("one ", "two", rest), "two", rest), "before a long rest");
        Check.eq(rest.length(), EditorText.place(rest + "two", EditorText.around(rest, "two", ""), "two", ""), "behind a long text");
    }
}
