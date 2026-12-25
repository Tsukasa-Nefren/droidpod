package me.hyunseob.droidpod;

import java.text.BreakIterator;

/**
 * Reading a long text in parts, and replacing one part of it. Plain strings
 * only, so it is tested without Android.
 */
final class LongText {
    private LongText() {
    }

    /** Whether position i of s is between the two halves of one character code. */
    private static boolean splits(String s, int i) {
        return i > 0 && i < s.length() && Character.isLowSurrogate(s.charAt(i)) && Character.isHighSurrogate(s.charAt(i - 1));
    }

    /**
     * At most max characters of s from offset on. A character that takes two
     * is never cut in half: it goes to the later part, so parts read one after
     * the other join to the whole text.
     */
    static String part(String s, int offset, int max) {
        int from = Math.min(offset, s.length());
        int to = (int) Math.min(s.length(), (long) offset + max);
        if (splits(s, from)) from--;
        if (splits(s, to)) to = to - 1 > from ? to - 1 : to + 1;
        return s.substring(from, Math.max(from, to));
    }

    /**
     * Whether s, as Android gave it, may be only the start of the text: it hands over at most 100,000
     * characters of a view and 10,000 of a field in a web page, one fewer when the last would be half of one.
     */
    static boolean mayBeCut(CharSequence s) {
        int n = s.length();
        return n == 100_000 || n == 99_999 || n == 10_000 || n == 9_999;
    }

    /** The start of s, ending in "…" when something was left out. */
    static String cut(String s, int max) {
        return s.length() > max ? part(s, 0, max) + "…" : s;
    }

    /** At most max characters of s that begin a little before position at, with "…" on each side where something was left out. */
    static String around(String s, int at, int max) {
        int from = Math.max(0, Math.min(at - max / 5, s.length() - max));
        if (splits(s, from)) from--;
        String part = part(s, from, max);
        return (from > 0 ? "…" : "") + part + (from + part.length() < s.length() ? "…" : "");
    }

    /**
     * Whether position i of s is inside what a person sees as one character: a
     * letter and its accent, the parts of a Korean syllable, or the parts of an
     * emoji. Replacing half of one would change the other half's look. Android's
     * own rules know more scripts; the ones here know the emoji its older versions do not.
     */
    static boolean inside(String s, int i, BreakIterator characters) {
        if (i <= 0 || i >= s.length()) return false;
        if (splits(s, i) || !characters.isBoundary(i)) return true;
        int before = s.codePointBefore(i), after = s.codePointAt(i);
        switch (Character.getType(after)) {
            case Character.NON_SPACING_MARK: // also the variation selectors
            case Character.ENCLOSING_MARK:
            case Character.COMBINING_SPACING_MARK:
                return true;
            default:
        }
        if (after == 0x200D) return true; // joiner
        if (before == 0x200D) return after > 0x2000; // joins emoji; in Persian or Hindi it stands between letters
        if (after >= 0x1F3FB && after <= 0x1F3FF) return true; // skin tone
        if (after >= 0xE0020 && after <= 0xE007F) return true; // the letters of a flag like Scotland's
        // Vowels and finals of a Korean syllable that is written in parts, as macOS names files.
        if ((after >= 0x1160 && after <= 0x11FF) || (after >= 0xD7B0 && after <= 0xD7FF)) {
            return (before >= 0x1100 && before <= 0x11FF) || (before >= 0xA960 && before <= 0xA97F)
                    || (before >= 0xAC00 && before <= 0xD7FF);
        }
        if (!isFlagHalf(after) || !isFlagHalf(before)) return false;
        int halves = 0;
        for (int at = i; at > 0 && isFlagHalf(s.codePointBefore(at)); at -= 2) halves++;
        return halves % 2 == 1;
    }

    private static boolean isFlagHalf(int codePoint) {
        return codePoint >= 0x1F1E6 && codePoint <= 0x1F1FF;
    }

    /** Where old occurs in a text. */
    static final class Found {
        /** How often it occurs; start and end are the first one, or the one that was asked for. */
        final int count;
        final int start;
        final int end;

        Found(int count, int start, int end) {
            this.count = count;
            this.start = start;
            this.end = end;
        }

        /** s with this occurrence replaced by text. */
        String splice(String s, String text) {
            return s.substring(0, start) + text + s.substring(end);
        }
    }

    /**
     * Looks for old in s, letter for letter. Only when it is nowhere, a
     * non-breaking or other wide space in one counts as a plain space in the
     * other: they look the same on screen and in what an agent sends back.
     * A place that begins or ends {@link #inside} a character does not count.
     */
    static Found find(String s, String old) {
        return find(s, old, 0);
    }

    /** @param index which of the places start and end are, from 0; with fewer places they are of none */
    static Found find(String s, String old, int index) {
        Found f = exact(s, old, index);
        return f.count > 0 ? f : exact(plainSpaces(s), plainSpaces(old), index);
    }

    /** The same with all spaces taken for the same: two places that look the same count as two. */
    static Found findAlike(String s, String old, int index) {
        return exact(plainSpaces(s), plainSpaces(old), index);
    }

    private static Found exact(String s, String old, int index) {
        int count = 0, first = -1;
        if (!old.isEmpty()) {
            BreakIterator characters = BreakIterator.getCharacterInstance();
            characters.setText(s);
            // One step at a time: "aa" is in "aaa" twice, and either could be meant.
            for (int i = s.indexOf(old); i >= 0; i = s.indexOf(old, i + 1)) {
                if (inside(s, i, characters) || inside(s, i + old.length(), characters)) continue;
                if (count++ == index) first = i;
            }
        }
        return new Found(count, first, first + old.length());
    }

    /**
     * How many characters at the end and at the start of text already stand there in place of s, so that only what is
     * between them has to be typed: {start, end}. The end counts first: a line that is added or taken away then goes
     * with the line before it, and the one behind it keeps its look. Cut only between whole characters, as they are
     * and as they will be. What is left to type is never a line break alone, which an editor takes for the Enter key.
     */
    static int[] kept(String s, Found place, String text) {
        String then = place.splice(s, text);
        int moved = then.length() - s.length(), end = place.end, max = Math.min(end - place.start, text.length());
        BreakIterator characters = BreakIterator.getCharacterInstance(), later = BreakIterator.getCharacterInstance();
        characters.setText(s);
        later.setText(then);
        int tail = 0, head = 0;
        while (tail < max && s.charAt(end - tail - 1) == then.charAt(end + moved - tail - 1)) tail++;
        while (tail > 0 && (inside(s, end - tail, characters) || inside(then, end + moved - tail, later))) tail--;
        while (head < max - tail && s.charAt(place.start + head) == text.charAt(head)) head++;
        while (head > 0 && (inside(s, place.start + head, characters) || inside(then, place.start + head, later))) head--;
        if (text.substring(head, text.length() - tail).equals("\n")) {
            if (head > 0 && (tail == 0 || text.charAt(head - 1) != '\n')) {
                do head--; while (head > 0 && inside(then, place.start + head, later));
            } else if (tail > 0) {
                do tail--; while (tail > 0 && inside(then, end + moved - tail, later));
            }
        }
        return new int[] {head, tail};
    }

    private static String plainSpaces(String s) {
        StringBuilder sb = new StringBuilder(s);
        for (int i = 0; i < sb.length(); i++) {
            if (Character.getType(sb.charAt(i)) == Character.SPACE_SEPARATOR) sb.setCharAt(i, ' ');
        }
        return sb.toString();
    }
}
