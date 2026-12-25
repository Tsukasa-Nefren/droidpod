package me.hyunseob.droidpod;

/** Tests LongText, the parts a long text is read in and the one place in it that is replaced. */
public final class LongTextTest {
    private LongTextTest() {
    }

    public static void run() {
        Check.eq("abc", LongText.part("abc", 0, 10), "long text: short");
        Check.eq("cd", LongText.part("abcdef", 2, 2), "long text: middle");
        Check.eq("", LongText.part("abc", 7, 5), "long text: past the end");
        Check.eq("", LongText.part("abc", Integer.MAX_VALUE, Integer.MAX_VALUE), "long text: largest numbers");
        Check.eq("ab…", LongText.cut("abcd", 2), "long text: cut");
        Check.eq("abcd", LongText.cut("abcd", 4), "long text: not cut");
        Check.eq("a…", LongText.cut("a\uD83D\uDE00b", 2), "long text: a cut keeps an emoji whole");

        Check.eq("abcdef", LongText.around("abcdef", 3, 6), "long text: around, all of it fits");
        Check.eq("abcde…", LongText.around("abcdefghij", 0, 5), "long text: around the start");
        Check.eq("…fghij", LongText.around("abcdefghij", 10, 5), "long text: around the end");
        Check.eq("…efghi…", LongText.around("abcdefghijklm", 5, 5), "long text: a little before the place, the rest behind it");
        String smile = "\uD83D\uDE00";
        for (int at = 0; at <= 20; at++) {
            String w = LongText.around(smile.repeat(10), at, 7).replace("…", "");
            Check.that(w.length() > 4 && w.length() <= 8 && w.replace(smile, "").isEmpty(), "long text: around keeps an emoji whole, at " + at + ": " + w.length());
        }

        String text = "x\uD83D\uDE00y\uD83D\uDE00\uD83D\uDE00 end";
        for (int max = 1; max <= text.length(); max++) {
            StringBuilder byLength = new StringBuilder();
            while (byLength.length() < text.length()) {
                String p = LongText.part(text, byLength.length(), max);
                Check.that(!p.isEmpty(), "long text: a part is never empty before the end, max " + max);
                Check.that(!Character.isLowSurrogate(p.charAt(0)) && !Character.isHighSurrogate(p.charAt(p.length() - 1)),
                        "long text: a part never holds half a character, max " + max);
                byLength.append(p);
            }
            Check.eq(text, byLength.toString(), "long text: parts join, max " + max);
            StringBuilder byMax = new StringBuilder();
            for (int at = 0; max > 1 && at < text.length(); at += max) byMax.append(LongText.part(text, at, max));
            if (max > 1) Check.eq(text, byMax.toString(), "long text: parts join in steps of max " + max);
        }

        String draft = "Dear Anna, see you on Monday.\nMonday is fine.";
        LongText.Found once = LongText.find(draft, "see you on Monday");
        Check.eq(1, once.count, "long text: once");
        Check.eq("Dear Anna, call me.\nMonday is fine.", once.splice(draft, "call me"), "long text: spliced");
        Check.eq("Dear Anna, .\nMonday is fine.", once.splice(draft, ""), "long text: deleted");
        Check.eq(2, LongText.find(draft, "Monday").count, "long text: twice");
        Check.eq(0, LongText.find(draft, "Tuesday").count, "long text: nowhere");
        Check.eq(0, LongText.find(draft, "monday").count, "long text: case counts");
        Check.eq(1, LongText.find(draft, "Monday.\nMonday").count, "long text: across a line break");
        Check.eq(2, LongText.find("aaa", "aa").count, "long text: overlapping places are two");
        Check.eq(0, LongText.find("aaa", "").count, "long text: empty is nowhere");
        String web = "call\u00A0me at 10\u202F000";
        LongText.Found wide = LongText.find(web, "call me");
        Check.eq(1, wide.count, "long text: a non-breaking space reads as a space");
        Check.eq("ring me at 10\u202F000", wide.splice(web, "ring me"), "long text: and the rest is left as it was");
        Check.eq(1, LongText.find("a b a\u00A0b", "a b").count, "long text: an exact place wins over one with another space");

        // What a person sees as one character is replaced as a whole or not at all.
        String[][] parts = {{"e\u0301", "e"}, {"e\u0301", "\u0301"}, {"\u2764\uFE0F", "\u2764"},
                {"\uD83D\uDC4D\uD83C\uDFFD", "\uD83D\uDC4D"}, {"\uD83D\uDC68\u200D\uD83D\uDC69", "\uD83D\uDC68"},
                {"\uD83D\uDC68\u200D\uD83D\uDC69", "\uD83D\uDC69"}, {"\u1112\u1161\u11AB", "\u1112\u1161"},
                {"\uD83C\uDDF0\uD83C\uDDF7", "\uD83C\uDDF7"}};
        for (String[] p : parts) {
            Check.eq(0, LongText.find("x" + p[0] + "y", p[1]).count, "long text: half of " + p[0] + " is not found");
            Check.eq(1, LongText.find("x" + p[0] + "y", p[0]).count, "long text: all of " + p[0] + " is found");
        }
        for (int n : new int[] {9_998, 9_999, 10_000, 10_001, 99_998, 99_999, 100_000, 100_001}) {
            Check.eq(n == 9_999 || n == 10_000 || n == 99_999 || n == 100_000, LongText.mayBeCut("x".repeat(n)), "long text: may be cut, " + n);
        }
        String flags = "\uD83C\uDDF0\uD83C\uDDF7\uD83C\uDDFA\uD83C\uDDF8";
        Check.eq(1, LongText.find(flags, "\uD83C\uDDFA\uD83C\uDDF8").count, "long text: the second of two flags");
        Check.eq(0, LongText.find(flags, "\uD83C\uDDF7\uD83C\uDDFA").count, "long text: halves of two flags");
        Check.eq(1, LongText.find("\uD55C\uAE00", "\uD55C").count, "long text: a whole Korean syllable");
        Check.eq(1, LongText.find("cafe\u0301 e", "e").count, "long text: a plain letter beside an accented one");

        // Of a replacement only what is new is typed, and what is typed makes the same text.
        kept("a [--\nSam] b", "Yes.\n\n--\nSam", 0, 6, "all of the old part stays");
        kept("[Hi\nSam]", "Hi\nyes\nSam", 2, 4, "a new line goes with the line before it");
        kept("[Hi\nyes\nSam]", "Hi\nSam", 2, 4, "so does one that is taken away");
        kept("b[aa]d", "aaa", 0, 2, "the same letters on both sides count once");
        kept("b[aaa]d", "aa", 0, 2, "and once when there are fewer");
        kept("[same]", "same", 0, 4, "nothing new");
        kept("[old]", "", 0, 0, "nothing left");
        kept("[onetwo]", "one\ntwo", 2, 3, "no line break alone");
        kept("[\nSam]", "\n\nSam", 0, 3, "nor where a line break is before it");
        kept("[cafe\u0301\nx]", "cafe\u0301\n\nx", 3, 2, "a letter goes with its accent there");
        kept("[cafe]", "cafe\u0301", 3, 0, "an accent goes with its letter");
        kept("[cafe\u0301]", "cafe", 3, 0, "also one that is taken away");
        kept("[\uD83D\uDE00]", "\uD83D\uDE01", 0, 0, "no half of a character code");
        kept("[\uD83C\uDDF0\uD83C\uDDF7]", "\uD83C\uDDFA\uD83C\uDDF8\uD83C\uDDF0\uD83C\uDDF7", 0, 4, "a flag before a flag");
        kept("[\uD83C\uDDF0\uD83C\uDDF7]", "\uD83C\uDDF7\uD83C\uDDF0\uD83C\uDDF7", 0, 0, "half a flag before a flag");
        kept("[\u1112\u1161]", "\u1112\u1161\u11AB", 0, 0, "a Korean syllable in parts");
        kept("[\uD558]", "\uD558\u11AB", 0, 0, "a final added to a whole one");
        // Every pair of short texts: a shorter way may never end in another text.
        String[] bits = {"", "a", "b", "\n", "\u0301", "\u1112", "\u1161", "\uD83D\uDC4D", "\uD83C\uDFFD", "\u200D"};
        for (int i = 0; i < 1000; i++) {
            for (int j = 0; j < 1000; j++) {
                String old = bits[i % 10] + bits[i / 10 % 10] + bits[i / 100], text2 = bits[j % 10] + bits[j / 10 % 10] + bits[j / 100];
                String s = "a" + old + "b";
                LongText.Found at = new LongText.Found(1, 1, 1 + old.length());
                int[] k = LongText.kept(s, at, text2);
                String typed = text2.substring(k[0], text2.length() - k[1]);
                String got = s.substring(0, 1 + k[0]) + typed + s.substring(1 + old.length() - k[1]);
                if (!got.equals(at.splice(s, text2)) || (typed.equals("\n") && !text2.equals("\n"))) {
                    Check.that(false, "long text: " + i + " to " + j + " keeps " + k[0] + " and " + k[1]);
                }
            }
        }
    }

    /** @param s the old part is between [ and ] */
    private static void kept(String s, String text, int head, int tail, String why) {
        int start = s.indexOf('['), end = s.indexOf(']') - 1;
        int[] kept = LongText.kept(s.replace("[", "").replace("]", ""), new LongText.Found(1, start, end), text);
        Check.eq(head + "+" + tail, kept[0] + "+" + kept[1], "long text: kept, " + why);
    }
}
