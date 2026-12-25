package me.hyunseob.droidpod;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Selector matching, as phone_click / phone_type target / find / read_list use it. */
final class SelectorTest {
    static void run() {
        textMatchesTextOrDescription();
        everyKeyMustMatch();
        resIdAndClassShortOrFull();
        regexMatchesAndRejectsBadPatterns();
        theCloseWordsOfDismissAdWantTheWholeLabel();
        catastrophicPatternsAreRejectedAtCompile();
        safePatternsStillCompile();
        patternsThatAgentsWriteAreTaken();
        regexInputIsCapped();
        aRepeatedGroupOfFixedPartsIsTaken();
        runawayRegexIsCut();
        withinString();
        unicodeSpacesCompareAsSpaces();
        whatLooksAlikeCompares();
        hyphensCompareAsHyphens();
        aCutTextFindsTheWholeOne();
        aTextCutThroughALetterFindsTheWholeOne();
        aSeparatorNamesAWholeRow();
        blankKeysAreLeftOut();
        readingOrder();
        readingOrderIsTransitive();
        describeNamesKeys();
        booleanFiltersDistinguishFalseFromOmitted();
    }

    private static Selector sel(String text, String desc, String hint, String re, String resId, String cls) {
        return new Selector(text, desc, hint, re, resId, cls, null, null);
    }

    private static void textMatchesTextOrDescription() {
        Selector s = sel("Send", null, null, null, null, null);
        Check.eq(Selector.EXACT, s.match("send", "", "", "", ""), "text: case-insensitive exact");
        Check.eq(Selector.EXACT, s.match("", "SEND", "", "", ""), "text also matches the description");
        Check.eq(Selector.PARTIAL, s.match("Send message", "", "", "", ""), "text: substring is partial");
        Check.eq(Selector.NONE, s.match("Sen", "", "", "", ""), "text: no match");
        Check.eq(Selector.NONE, s.match(null, null, null, null, null), "null fields never match");

        Selector d = sel(null, "Back", null, null, null, null);
        Check.eq(Selector.NONE, d.match("Back", "", "", "", ""), "desc does not look at the text");
        Check.eq(Selector.EXACT, d.match("", "back", "", "", ""), "desc exact");
        Check.eq(Selector.PARTIAL, d.match("", "Navigate back", "", "", ""), "desc partial");

        Selector h = sel(null, null, "Search", null, null, null);
        Check.eq(Selector.EXACT, h.match("", "", "search", "", ""), "hint exact");
        Check.eq(Selector.NONE, h.match("Search", "", "", "", ""), "hint does not look at the text");
    }

    private static void everyKeyMustMatch() {
        Selector s = sel("OK", null, null, null, "confirm", "Button");
        Check.eq(Selector.EXACT, s.match("OK", "", "", "com.app:id/confirm", "android.widget.Button"), "all keys");
        Check.eq(Selector.NONE, s.match("OK", "", "", "com.app:id/cancel", "android.widget.Button"), "res_id differs");
        Check.eq(Selector.NONE, s.match("OK", "", "", "com.app:id/confirm", "android.widget.TextView"), "class differs");
        Check.eq(Selector.PARTIAL, s.match("OK now", "", "", "com.app:id/confirm", "android.widget.Button"),
                "one partial key makes the match partial");
        Check.that(sel(null, null, null, null, null, null).isEmpty(), "no keys: empty");
        Check.that(new Selector(null, null, null, null, null, null, Selector.ofString("x"), 1).isEmpty(),
                "within and index alone are still empty");
        Check.that(sel("  ", null, null, null, "#", null).isEmpty(), "blank keys count as absent");
    }

    private static void resIdAndClassShortOrFull() {
        Check.that(sel(null, null, null, null, "send", null).resIdMatches("com.chat:id/send"), "short res_id");
        Check.that(sel(null, null, null, null, "com.chat:id/send", null).resIdMatches("com.chat:id/send"), "full res_id");
        Check.that(sel(null, null, null, null, "#send", null).resIdMatches("com.chat:id/send"), "#res_id");
        Check.that(!sel(null, null, null, null, "sen", null).resIdMatches("com.chat:id/send"), "res_id is not a substring match");
        Check.that(!sel(null, null, null, null, "send", null).resIdMatches(""), "no res_id on the node");
        Check.that(sel(null, null, null, null, null, "edittext").classMatches("android.widget.EditText"), "short class, any case");
        Check.that(sel(null, null, null, null, null, "android.widget.EditText").classMatches("android.widget.EditText"), "full class");
        Check.that(sel(null, null, null, null, null, "Inner").classMatches("com.app.Outer$Inner"), "nested class");
        Check.that(sel(null, null, null, null, null, "RadialTimePickerView$RadialPickerTouchHelper")
                .classMatches("android.widget.RadialTimePickerView$RadialPickerTouchHelper"),
                "nested class as the tree shows it (Outer$Inner)");
        Check.that(sel(null, null, null, null, null, "radialtimepickerview$radialpickertouchhelper")
                .classMatches("android.widget.RadialTimePickerView$RadialPickerTouchHelper"), "Outer$Inner, any case");
        Check.that(!sel(null, null, null, null, null, "RadialTimePickerView")
                .classMatches("android.widget.RadialTimePickerView$RadialPickerTouchHelper"), "the outer class alone does not match");
        Check.that(!sel(null, null, null, null, null, "Edit").classMatches("android.widget.EditText"), "class is not a substring match");
    }

    private static void regexMatchesAndRejectsBadPatterns() {
        Selector s = sel(null, null, null, "Total: [0-9,]+ won", null, null);
        Check.eq(Selector.EXACT, s.match("Total: 12,300 won", "", "", "", ""), "regex finds in text");
        Check.eq(Selector.EXACT, s.match("", "Total: 9 won", "", "", ""), "regex finds in desc");
        Check.eq(Selector.NONE, s.match("Total: free", "", "", "", ""), "regex no match");
        Check.eq(Selector.NONE, sel("Total", null, null, "^x$", null, null).match("Total", "", "", "", ""),
                "regex and text must both match");
        boolean threw = false;
        try {
            sel(null, null, null, "([a-z", null, null);
        } catch (Selector.InvalidRegex e) {
            threw = true;
        }
        Check.that(threw, "a bad pattern is invalid_regex");
        threw = false;
        char[] big = new char[Selector.MAX_REGEX_CHARS + 1];
        Arrays.fill(big, 'a');
        try {
            sel(null, null, null, new String(big), null, null);
        } catch (Selector.InvalidRegex e) {
            threw = true;
        }
        Check.that(threw, "an overlong pattern is invalid_regex");
    }

    /** The patterns of dismissAd in tsfunnel/script_engine.go, which swallows a refusal. */
    private static void theCloseWordsOfDismissAdWantTheWholeLabel() {
        String[] patterns = {
            "^(?i)\\s*(x|[×✕✖]|close|skip|no thanks|not now|later)\\s*$",
            "^(?i)\\s*((close|skip|dismiss)( .{1,20})? (ads?|advert|advertisement)|((ad|interstitial) )?close button)\\s*$",
            "^\\s*(닫기|나중에|건너뛰기|광고 ?(닫기|건너뛰기))\\s*$",
        };
        String[] buttons = {"Close", "CLOSE ", "×", "Close ad", "Close this ad", "Skip Ads", "Interstitial close button",
            "광고닫기", "광고 닫기", "닫기", "나중에"};
        String[] others = {"Close Inbox tab", "Skip to content", "Skip intro", "Close account", "Closed", "Done", "Dismiss",
            "탭 닫기", "나중에 보기", "건너뛰기 설정", "이 창을 닫기 전에"};
        for (String re : patterns) {
            Selector s = sel(null, null, null, re, null, null);
            for (String label : others) Check.eq(Selector.NONE, s.match(label, label, "", "", ""), re + " on " + label);
        }
        for (String label : buttons) {
            int found = 0;
            for (String re : patterns) if (sel(null, null, null, re, null, null).match("", label, "", "", "") == Selector.EXACT) found++;
            Check.eq(1, found, "a pattern of dismissAd finds " + label);
        }
    }

    private static boolean rejected(String re) {
        try {
            Selector.compile(re);
            return false;
        } catch (Selector.InvalidRegex e) {
            return true;
        }
    }

    /**
     * Android's Matcher copies its input with toString() and never reads it
     * through TimedChars, so a pattern that can backtrack badly must never
     * get to run there: compile() refuses it up front.
     */
    private static void catastrophicPatternsAreRejectedAtCompile() {
        String[] bad = {
            "(.*?a){30}x", "(a+)+$", "(a|aa)+$", "(\\w+)*", "(a*)*b", "(?:a+)+", "((a+))+", "(a|b)*c",
            "(a?)+", "((a|b)c)+", "(x+x+)+y", "(\\d+,){3}",
            "(a)\\1", "(?<n>a)\\k<n>", "\\9",
            "(?=a)b", "(?!a)b", "(?<=a)b", "(?<!a)b",
            "a{21}", "a{0,100}", ".{1,50}", "a{25,}",
            ".*.*.*x", "a+b+c+", "\\s*(\\d+)\\s*won",
            "(?x)a b", "(?ix:a)",
            "a|b|c|d|e|f|g|h|i|j|k|l|m|n|o|p|q|r|s|t|u|v",
            "((((((a))))))",
            "a?".repeat(40) + "b", ".{0,20}".repeat(5) + "x", "(a|a)".repeat(20) + "b", "(a|ab)".repeat(20) + "c", "(?i)" + "(\u00df|ss)".repeat(20) + "b",
            "(a|b)?".repeat(20) + "c", "a*a*" + "a?".repeat(11) + "b", "(b|" + "a?".repeat(40) + ")c", "(a?b?|b)".repeat(16) + "c",
            "(" + "a?".repeat(10) + ")?(" + "a?".repeat(10) + ")b", "(?m)^" + "a?".repeat(20) + "b",
            "(((((.{0,20}).{0,20}).{0,20}).{0,20}).{0,20}).{0,20}x", "(.{0,20}).{0,20}(.{0,20}).{0,20}.{0,20}x",
            "\\c[?(a+)+b", "[\\c[]?(a+)+b", "[\\Q[\\E]?(a+)+b",
            "(,\\d{2,3})*", "(\\d ?){11}", "(\\d ?){4,11}", "(a|ab){11}c", "((\\d ?){2}){2}", "((a{20}){20}){20}", "((){20}){20}", "(\\d ?){9}(\\d ?){9}(\\d ?){9}x",
            "(\\.\\d+){1,3}", "(.{0,20}){3}x", "(a|b?){11}c", "(\\d ?){2,}", "(\\d ?)+?x", "(\\d ?){4,11}+x", "(?i)(\uD801\uDC00|\uD801\uDC28){20}x", "(?i)" + "(\uD801\uDC00|\uD801\uDC28)".repeat(20) + "x", "(a{0,20}){20}b", "((a?){1}b?){20}c",
            "^?a*a*" + "a?".repeat(13) + "b", "^{0}a*a*" + "a?".repeat(13) + "b",
        };
        for (String re : bad) Check.that(rejected(re), "rejected at compile: " + re);
        // Android takes (?#...) as a comment, which would hide what is in it. A desktop JVM does not know it.
        String said = "";
        try {
            Selector.checkSafe("(?#[)(a+)+(?#])b");
        } catch (Selector.InvalidRegex e) {
            said = e.getMessage();
        }
        Check.that(said.contains("comments"), "a comment is refused: " + said);
        // And through the selector, as the tools see it.
        boolean threw = false;
        try {
            sel(null, null, null, "(a+)+$", null, null);
        } catch (Selector.InvalidRegex e) {
            threw = true;
        }
        Check.that(threw, "a selector with (a+)+$ is invalid_regex");
    }

    private static void safePatternsStillCompile() {
        String[] good = {
            "Total: [0-9,]+ won", "^\\d{4}-\\d{2}-\\d{2}$", "(?i)send", "(?i:ok|cancel)", "(\\d+) items",
            "\\p{L}+ \\d+", "[a-z]{1,20}", "(ab)?c*", "a++b", "\\Q(a+)+\\E", "[(+*]+", "(?<amount>\\d+)원",
            "\\$\\d+\\.\\d{2}", "(foo|bar) baz", "(a{20}){20}", "(\\d ?){10}", "(\\d ?){4,8}?", "(,\\d{3})*+",
        };
        for (String re : good) Check.that(!rejected(re), "still compiles: " + re);
        Check.eq(Selector.EXACT, sel(null, null, null, "\\Q(a+)+\\E", null, null).match("x(a+)+y", "", "", "", ""),
                "quoted text is literal");
    }

    private static void regexInputIsCapped() {
        char[] cs = new char[Selector.MAX_REGEX_INPUT + 50];
        Arrays.fill(cs, 'a');
        String longText = new String(cs) + "TAIL";
        Selector tail = sel(null, null, null, "TAIL", null, null);
        Check.eq(Selector.NONE, tail.match(longText, "", "", "", ""), "text past the input cap is not searched");
        Selector head = sel(null, null, null, "^a+", null, null);
        Check.eq(Selector.EXACT, head.match(longText, "", "", "", ""), "the start of a long text still matches");
    }

    /** What agents write, or may well write, for the labels of apps: none of it is so ambiguous that it runs for long. */
    private static void patternsThatAgentsWriteAreTaken() {
        String months = "(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)", days = "(Mon|Tue|Wed|Thu|Fri|Sat|Sun)";
        String longMonths = "(January|February|March|April|May|June|July|August|September|October|November|December)";
        String[] patterns = {
            // From the guides, the tests and the task rounds.
            "^", ".*", "sign-in code", "^Inbox", "^Monday 18 January, .*", "^\\d\\d:\\d\\d$", "(Every|2027|Reminder)", "^\\+[0-9].*",
            "zz-judge-a[.]txt.*\\|", "minute|second", "^Tuesday . April.*", "^(Custom repeat|Every ).*", "Monday.*|Q7KD4M",
            "Add a language|Suggested|All languages|Search", "(events?|no events)$", "(?i)streamhavn|code", "^#10485 ",
            "\u20ac|jacket|socks", "^Jeju packing list 2 \\|", ".*chosen|Continue", "10:00 \u2013 12:00", "DON.T ALLOW",
            "(?i)(booked|booking number|reference|confirmed|did not answer|Vino|Back to)", "(Wed|Thu|Sat) .*", "^(DELETE|Delete)$",
            // Prices and amounts.
            "\\$\\d+(\\.\\d{2})?", "^\\d{1,3}(,\\d{3})?(,\\d{3})?(\\.\\d{2})? ?(\u20ac|EUR|USD)?$", "(\u20ac|\\$|\u00a3) ?\\d{1,3}([.,]\\d{3})?([.,]\\d{2})?",
            "\\d{1,3}(,\\d{3})?(,\\d{3})?\uc6d0", "(?i)total:? ?(USD|EUR|KRW)? ?[\\d.,]+", "[-+\u2212]? ?\\d{1,3}([., ]\\d{3})?([., ]\\d{3})?([.,]\\d{1,2})? ?(\u20ac|\\$|USD|EUR|kr|z\u0142)?",
            "\u20a9 ?\\d{1,3}(,\\d{3})?(,\\d{3})?", "(?i)(sub)?total.{0,20}\\d+[.,]\\d{2}", "\\d+(\\.\\d+)? ?%", "\\d+ (items?|Artikel|\uac1c)",
            // Times and durations.
            "\\d{1,2}:\\d{2}(:\\d{2})?", "\\d{1,2}:\\d{2} ?(AM|PM|am|pm)?", "(?i)\\d{1,2}(:\\d{2})? ?(a\\.?m\\.?|p\\.?m\\.?)",
            "\\d{1,2}:\\d{2} ?(AM|PM)?( ?- ?\\d{1,2}:\\d{2} ?(AM|PM)?)?", "\\d{1,2}:\\d{2} ?(AM|PM)? ?[-\u2013] ?\\d{1,2}:\\d{2} ?(AM|PM)?.*",
            "\\w+ \\d{1,2}, \\d{1,2}:\\d{2} ?(AM|PM)? ?[-\u2013] ?\\d{1,2}:\\d{2} ?(AM|PM)?.*", "(\\d{1,2} ?h(ours?)? ?)?\\d{1,2} ?min(utes?)?",
            "(?i)(\\d{1,2} ?(hours?|hrs?|h),? ?)?(\\d{1,2} ?(minutes?|mins?|m),? ?)?(\\d{1,2} ?(seconds?|secs?|s))?", "(\uc624\uc804|\uc624\ud6c4) ?\\d{1,2}:\\d{2}",
            "(\uc624\uc804|\uc624\ud6c4)? ?\\d{1,2}\uc2dc( ?\\d{1,2}\ubd84)?( ?~ ?(\uc624\uc804|\uc624\ud6c4)? ?\\d{1,2}\uc2dc( ?\\d{1,2}\ubd84)?)?", "(?i)(in )?\\d+ (seconds?|minutes?|hours?|days?|weeks?|months?|years?)( ago)?",
            // Dates.
            "^\\d{4}-\\d{2}-\\d{2}$", "\\d{4}[-./]\\d{1,2}[-./]\\d{1,2}", "\\d{1,2}[./-]\\d{1,2}[./-](\\d{4}|\\d{2})", "\\d{4}\ub144 ?\\d{1,2}\uc6d4 ?\\d{1,2}\uc77c ?(\\([\uc6d4\ud654\uc218\ubaa9\uae08\ud1a0\uc77c]\\))?",
            "\\d{1,2}\uc6d4 \\d{1,2}\uc77c.*(\uc624\uc804|\uc624\ud6c4) \\d+:\\d{2}", months + " \\d{1,2}(, \\d{4})?", "(?i)" + months.toLowerCase() + "[a-z]* \\d{1,2}(st|nd|rd|th)?(, \\d{4})?",
            longMonths + " \\d{1,2},? \\d{4}.*\\d+:\\d{2} ?(AM|PM)?", days + ".*\\d+:\\d\\d ?(AM|PM)?", "(?i)" + days + "[a-z]*,? " + months + "[a-z]*\\.? \\d{1,2}(,? \\d{4})?",
            days + ",? " + months + " \\d{1,2},? \\d{1,2}:\\d{2} ?(AM|PM)?.*", "^" + days + "[a-z]*,? \\d{1,2}\\.? " + months + "[a-z]*\\.?,? ?(\\d{4})?",
            "(?i)(today|tomorrow|yesterday|" + days + "),? ?(at )?\\d{1,2}:\\d{2} ?(AM|PM)?", "(Montag|Dienstag|Mittwoch|Donnerstag|Freitag|Samstag|Sonntag), \\d{1,2}\\. (M\u00e4rz|April|Mai|Dezember|J\u00e4nner)( \\d{4})?",
            "(\u00d6sterreich|\u00c4gypten|D\u00e4nemark) ?(\\(\\+\\d{1,3}\\))?",
            // Phone numbers, addresses, codes.
            "\\+?\\d{1,3}[ -]?\\d{2,4}[ -]?\\d{3,4}[ -]?\\d{4}", "\\(?\\d{3}\\)?[ .-]?\\d{3}[ .-]?\\d{4}", "(\\+\\d{1,3}[ .-]?)?\\(?\\d{2,4}\\)?[ .-]?\\d{3,4}[ .-]?\\d{3,4}( ?(x|ext\\.?) ?\\d{1,5})?",
            "01[016789]-?\\d{3,4}-?\\d{4}", "^\\+49 ?\\(?0?\\)?\\d{2,5}[ /-]?\\d{3,8}(-\\d{1,4})?$", "[\\w.+-]+@example\\.com", "[\\w.]+@[\\w.]+", "(?i)^[a-z0-9._%+-]{1,20}@[a-z0-9.-]{1,20}\\.[a-z]{2,6}$",
            "https?://(www\\.)?example\\.(com|org).*", "\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}(:\\d{1,5})?", "([0-9A-F]{2}:)?[0-9A-F]{2}:[0-9A-F]{2}",
            "\\b\\d{6}\\b", "\\b[A-Z0-9]{3}-?[A-Z0-9]{3}\\b", "[A-Z]{2}\\d{2} ?\\d{4} ?\\d{4} ?\\d{4} ?\\d{4} ?\\d{0,2}", "[A-Z]{2,3} ?\\d{2,4}", "(?i)(gate|platform|gleis) ?[a-z]?\\d{1,2}[a-z]?",
            // Optional words, and words in any of several forms.
            "Order #\\d+ ?- ?\\d+ ?items?", ".{0,20}price.{0,20}USD.{0,20}", "(?i)(accept|agree|allow|ok|okay|got it|continue|yes|confirm|i understand)( all)?( cookies)?", "(?i)^(no,? )?(thanks|thank you|not now|later|skip|cancel|close|dismiss)[.!]?$",
            "(?i)(sign|log) ?-?(in|on|out|off)", "(?i)(add|save|put|move)( it| this| item)?( to| in)?( my| the| your)? (cart|bag|basket|list|favou?rites|wish ?list)", "(?i)colou?rs?|gr[ae]ys?",
            "\\d+ (new|unread)? ?(messages?|e-?mails?|notifications?)", "(?i)unread,? ?(from )?anna.*(invoice|receipt)s?.*", "(?i)battery:? ?\\d{1,3} ?%(,? ?(charging|full|not charging))?", "Wi.?Fi.{0,5}\\|.{0,20}([Cc]onnected|[Oo]n)",
            "(\ub2eb\uae30|\ub098\uc911\uc5d0|\ud655\uc778|\ucde8\uc18c|\ub2e4\uc74c|\uc774\uc804|\uc644\ub8cc|\uc800\uc7a5|\uc0ad\uc81c|\uacf5\uc720)( ?\ud558\uae30)?", "\uc77d\uc9c0 \uc54a\uc740 (\uba54\uc77c|\uba54\uc2dc\uc9c0|\uc54c\ub9bc) ?\\d{1,3}\uac1c?", "[\uac00-\ud7a3]{2,4} ?(\ub2d8|\uc528|\uc120\uc0dd\ub2d8)?",
            "(IMG|PXL|Screenshot|VID)_\\d{8}[_-]\\d{6}(_\\d{1,3})?(~\\d)?\\.(jpe?g|png|heic|mp4)", "(?i).*\\.(pdf|docx?|xlsx?|pptx?|txt|zip)$", "\\d+([.,]\\d+)? ?([KMG]i?)?B", "v?\\d{1,2}\\.\\d{1,3}(\\.\\d{1,5})?(-(alpha|beta|rc)\\.?\\d{0,2})?",
            // From a second collection.
            "(?i)(mon|tue|wed|thu|fri|sat|sun).*(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec).*\\d{1,2}",
            "(?i)(Mon|Tue|Wed|Thu|Fri|Sat|Sun)\\w*,? (Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)\\w* \\d{1,2}",
            "(?i)^(mon|tue|wed|thu|fri|sat|sun)\\w*,? (jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)\\w* \\d{1,2}$",
            "^(?i)(mon|tue|wed|thu|fri|sat|sun)\\w*,? (jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)\\w* \\d{1,2}$",
            "\\d{1,2}\\. (Januar|Februar|M\u00e4rz|April|Mai|Juni|Juli|August|September|Oktober|November|Dezember) \\d{4}.*",
            "(Mo|Di|Mi|Do|Fr|Sa|So)\\.?,? \\d{1,2}\\. ?(Jan|Feb|M\u00e4r|Apr|Mai|Jun|Jul|Aug|Sep|Okt|Nov|Dez)\\w*\\.? \\d{1,2}:\\d{2}",
            "(?i)(accept|agree|allow|ok|got it|continue|akzeptieren|zustimmen|alle).*(all|cookies?|alle)?",
            "(?i)^(accept|agree|allow|ok|got it|continue|akzeptieren|zustimmen)( all| alle)?( cookies?)?$",
            "(?i).*(accept|agree|allow|ok|got it|continue).*",
            "(?i).*(accept|agree|allow|ok|got it|continue) ?(all|cookies?)?.*",
            "\\d{1,3}([.,]\\d{3})?([.,]\\d{2})? ?(\u20ac|EUR|USD|\\$)",
            "(\u20ac|EUR|USD|\\$) ?\\d+([.,]\\d{1,2})?",
            "\\d+([.,]\\d{1,2})? ?(\u20ac|EUR|USD|\\$).*",
            "\\d+([.,]\\d{1,2})? ?(\u20ac|EUR|USD|\\$|\uc6d0).*(sale|off|discount|rabatt)?",
            "\\d+ ?(min|mins|minutes|h|hr|hrs|hours)( ?\\d+ ?(min|mins|minutes))?",
            "\\d{1,2}[./-]\\d{1,2}[./-](\\d{4}|\\d{2})",
            "\\d{1,2}[./-]\\d{1,2}[./-]\\d{2,4},? \\d{1,2}:\\d{2}(:\\d{2})? ?(AM|PM|am|pm)?",
            "[A-Za-z0-9._%-]+@[A-Za-z0-9-]{1,20}\\.[a-z]{2,6}",
            "(https?://)?(www\\.)?[a-z0-9-]+\\.(com|org|net|de|co\\.kr)(/.*)?",
            "\\(?\\d{3}\\)?[-. ]?\\d{3}[-. ]?\\d{4}",
            "\\+?\\d{1,3}[-. ]?\\(?\\d{1,4}\\)?[-. ]?\\d{1,4}[-. ]?\\d{1,9}",
            "(\uc624\uc804|\uc624\ud6c4) ?\\d{1,2}:\\d{2}",
            "\\d{1,2}\uc6d4 ?\\d{1,2}\uc77c( ?\\(?(\uc6d4|\ud654|\uc218|\ubaa9|\uae08|\ud1a0|\uc77c)\\)?)?.*",
            "(\ud655\uc778|\ub2eb\uae30|\ucde8\uc18c|\ub3d9\uc758|\ud5c8\uc6a9).*",
            "(?i)(unread|new|neue?|ungelesen).*(message|mail|nachricht)(s|en)?",
            "(?i)(unread|new|neue?|ungelesen).*(message|mail|chat|nachricht)(s|en)?.*",
            "Page \\d+ (of|/) \\d+",
            "(?i)(delivered|delivery|arriving|arrives|zustellung|lieferung).*(today|tomorrow|heute|morgen|monday|tuesday|wednesday|thursday|friday|saturday|sunday)",
            "(?i)(delivered|delivery|arriving|arrives|zustellung|lieferung).*(today|tomorrow|heute|morgen|monday|tuesday|wednesday|thursday|friday|saturday|sunday).*",
            "(?i)(gate|terminal|seat|platz|gleis|platform) ?:? ?[A-Z]?\\d{1,3}[A-Z]?",
            "\\b(1|2|3|4|5|6|7|8|9|10|11|12):[0-5][0-9] ?(AM|PM)\\b.*",
            "(?i)(error|failed|failure|invalid|incorrect|wrong|denied).*(password|login|sign ?in|account|credentials?).*",
            "[★☆]?\\d[.,]\\d ?\\(\\d+[.,]?\\d*\\)",
            // Places, temperatures, stars.
            ".{0,20}price.{0,20}USD.{0,20}.*", "(?i)(room|zimmer|suite|apt\\.?|unit) ?(no\\.?|nr\\.?|#)? ?\\d{1,4}[a-z]?", "\\d{1,2} ?\u00b0 ?[CF]?( ?/ ?-?\\d{1,2} ?\u00b0 ?[CF]?)?", "[1-5]([.,]\\d)? ?(stars?|\u2605|von 5|out of 5)( ?\\(\\d{1,3}(,\\d{3})?\\))?",
        };
        for (String re : patterns) {
            String refusal = "";
            try {
                Selector.compile(re);
            } catch (Selector.InvalidRegex e) {
                refusal = e.getMessage();
            }
            Check.eq("", refusal, "taken: " + re);
        }
    }

    /** Groups of digits as prices, codes and card numbers have them: each round of the group fits in one way, or in a few. */
    private static void aRepeatedGroupOfFixedPartsIsTaken() {
        String[][] takes = {
            {"\\d{1,3}(,\\d{3})*\uc6d0", "\ucd1d 1,234,500\uc6d0", "\ucd1d 1,234,500"}, {"[\u20a9$\u20ac\u00a3\u00a5]\\s?\\d{1,3}(,\\d{3})*(\\.\\d{2})?", "Total $ 12,345.60", "Total 12,345.60"},
            {"^\\d{1,3}(?:\\.\\d{3})+,\\d{2} \u20ac$", "1.234.567,00 \u20ac", "1.234.56,00 \u20ac"}, {"(\\d ?){6}", "Code: 482 913", "Code: 482 91"},
            {"(\\d[ -]?){4,8}", "12-34 56", "12-3"}, {"[A-Z0-9]{4}(-[A-Z0-9]{4}){2,3}", "Key AB12-CD34-EF56", "Key AB12-CD34-EF5"},
            {"^(\\d{4}[ -]){3}\\d{4}$", "1234 5678-9012 3456", "1234 5678 9012 345"}, {"([0-9A-F]{2}:){5}[0-9A-F]{2}", "MAC 00:1A:2B:3C:4D:5E", "MAC 00:1A:2B:3C:4D"},
        };
        for (String[] t : takes) {
            Selector s = sel(null, null, null, t[0], null, null);
            Check.eq(Selector.EXACT, s.match(t[1], "", "", "", ""), t[0] + " finds " + t[1]);
            Check.eq(Selector.NONE, s.match(t[2], "", "", "", ""), t[0] + " does not find " + t[2]);
        }
    }

    /** A second line on a desktop JVM: a pattern that got past compile() still runs into the clock. */
    private static void runawayRegexIsCut() {
        // The JDK memoizes simple nested loops such as (a+)+$; this one it cannot.
        java.util.regex.Pattern raw = java.util.regex.Pattern.compile("(.*?a){30}x");
        char[] cs = new char[60];
        Arrays.fill(cs, 'a');
        String evil = new String(cs) + "!";
        long t0 = System.nanoTime();
        boolean timedOut = false;
        try {
            Selector.find(raw, evil);
        } catch (Selector.RegexTimeout e) {
            timedOut = true;
        }
        long ms = (System.nanoTime() - t0) / 1_000_000;
        Check.that(timedOut, "catastrophic backtracking runs into the clock");
        Check.that(ms < 2000, "and stops quickly (" + ms + "ms)");
    }

    private static void unicodeSpacesCompareAsSpaces() {
        Selector s = sel("\uc624\uc804 7:45", null, null, null, null, null);
        Check.eq(Selector.EXACT, s.match("\uc624\uc804\u200a7:45", "", "", "", ""), "hair space");
        Check.eq(Selector.EXACT, s.match("\uc624\uc804\u202f7:45", "", "", "", ""), "narrow no-break space");
        Check.eq(Selector.EXACT, s.match("\uc624\uc804\u00a0 7:45", "", "", "", ""), "a run of spaces is one");
        Check.eq(Selector.PARTIAL, s.match("\uc54c\ub78c \uc624\uc804\u20097:45", "", "", "", ""), "thin space, substring");
        Check.eq(Selector.EXACT, sel("7:45\u3000AM", null, null, null, null, null).match("7:45 am", "", "", "", ""),
                "ideographic space in the selector");
        Check.eq(Selector.EXACT, sel(null, "Wi-Fi on", null, null, null, null).match("", "Wi-Fi\u00a0on", "", "", ""), "desc");
        Check.eq(Selector.EXACT, sel(null, null, "Search apps", null, null, null).match("", "", "Search\u2007apps", "", ""), "hint");
        Check.eq(Selector.NONE, s.match("\uc624\uc8047:45", "", "", "", ""), "a missing space is not a space");
        // text_regex sees the text as it is.
        Check.eq(Selector.NONE, sel(null, null, null, "\uc804 7", null, null).match("\uc624\uc804\u200a7:45", "", "", "", ""),
                "regex is not normalized");
        Check.eq("a b", Selector.norm(" A\u00a0\u2009 b "), "norm trims and collapses");
    }

    /** Nobody who reads a label from the screen sees marks that show nothing, or that a letter is written in two parts. */
    private static void whatLooksAlikeCompares() {
        String[][] alike = {
            {"Daten\u00adschutz\u00aderkl\u00e4rung", "Datenschutzerkl\u00e4rung"},
            {"\u1107\u1169\u1100\u1169\u1109\u1165.pdf", "\ubcf4\uace0\uc11c.pdf"},
            {"Ru\u0308ckseite", "R\u00fcckseite"},
            {"\u2068J\u00fcrgen\u2069 added you", "J\u00fcrgen added you"},
            {"\u202a+49 170 1\u202c", "+49 170 1"},
            {"\uf914 cafe\u0301", "\u6a02 caf\u00e9"},
            {"a \u200e b", "a b"},
        };
        for (String[] two : alike) {
            Check.eq(Selector.EXACT, sel(two[1], null, null, null, null, null).match(two[0], "", "", "", ""), "looks like " + two[1]);
            Check.eq(Selector.EXACT, sel(two[0], null, null, null, null, null).match(two[1], "", "", "", ""), "and the other way round");
            Check.eq(Selector.PARTIAL, sel(null, two[1], null, null, null, null).match("", "x " + two[0] + " | y", "", "", ""), "in a row: " + two[1]);
        }
        Check.eq(Selector.NONE, sel("Ruckseite", null, null, null, null, null).match("Ru\u0308ckseite", "", "", "", ""), "an accent counts");
        Check.eq(Selector.NONE, sel("a b", null, null, null, null, null).match("a\u00adb", "", "", "", ""), "a mark is no space");
        for (String nothing : new String[] {"\u00ad", "\u200e", "\u061c", "\u2068\u2069", " \u202a "}) {
            Check.that(Selector.blank(nothing) && sel(nothing, null, null, null, null, null).isEmpty(), "a mark alone is no text to look for");
        }
    }

    /** A tree cuts a text by its length, which can be in the middle of a letter. */
    private static void aTextCutThroughALetterFindsTheWholeOne() {
        String start = "a line of the tree is cut after so many characters, and then a sign says that ";
        String[][] cuts = {{"\ud83d\ude00 smiles", "?"}, {"\u1112\u1161\u11ab", "\u1112\u1161"}, {"\u1112\u1161\u11ab", "\u1112"}, {"e\u0301t\u00e9", "e"}};
        for (String[] two : cuts) {
            Check.eq(Selector.EXACT, sel(start + two[1] + "\u2026", null, null, null, null, null).match(start + two[0], "", "", "", ""), "cut through a letter");
        }
        String korean = java.text.Normalizer.normalize("\ub300\ud55c\ubbfc\uad6d \uc11c\uc6b8 \ud2b9\ubcc4\uc2dc \uac15\ub0a8\uad6c \ubcf4\uace0\uc11c \ucd5c\uc885 \uc218\uc815\ubcf8 ".repeat(8), java.text.Normalizer.Form.NFD);
        for (int max = 80; max < 300; max++) {
            Check.eq(Selector.EXACT, sel(korean.substring(0, max) + "\u2026", null, null, null, null, null).match(korean, "", "", "", ""), "letters in parts, cut at " + max);
        }
        Selector four = sel(start + "Jan 4\u2026", null, null, null, null, null);
        Check.eq(Selector.EXACT, four.match(start + "Jan 4, room 12", "", "", "", ""), "the row it was copied from");
        Check.eq(Selector.NONE, four.match(start + "Jan 9, room 31", "", "", "", ""), "not one that differs in the last letter shown");
        Check.eq(Selector.NONE, four.match(start + "Jan ", "", "", "", ""), "nor one that ends before it");
    }

    /** Android writes Wi‑Fi with a hyphen that does not break. */
    private static void hyphensCompareAsHyphens() {
        Selector s = sel("Mobile, Wi-Fi, hotspot", null, null, null, null, null);
        Check.eq(Selector.EXACT, s.match("Mobile, Wi\u2011Fi, hotspot", "", "", "", ""), "no-break hyphen in the text");
        Check.eq(Selector.EXACT, sel(null, "Wi\u2010Fi", null, null, null, null).match("", "Wi-Fi", "", "", ""), "in the selector");
        Check.eq(Selector.NONE, sel("Wi-Fi", null, null, null, null, null).match("Wi\u2013Fi", "", "", "", ""), "a dash is none");
        Check.eq(Selector.NONE, sel(null, null, null, "Wi-Fi", null, null).match("Wi\u2011Fi", "", "", "", ""),
                "text_regex sees the text as it is");
    }

    private static void aCutTextFindsTheWholeOne() {
        String whole = "All of this is one long message ".repeat(20);
        for (int max : new int[] {80, 120, 200, 300, 500}) {
            Selector s = sel(whole.substring(0, max) + "…", null, null, null, null, null);
            Check.eq(Selector.EXACT, s.match(whole, "", "", "", ""), "cut at " + max);
            Check.eq(Selector.NONE, s.match("So: " + whole, "", "", "", ""), "only from the start");
        }
        Check.eq(Selector.NONE, sel("Loading…", null, null, null, null, null).match("Loading the page", "", "", "", ""),
                "a short text with dots is not a cut one");
    }

    private static void blankKeysAreLeftOut() {
        String[] blanks = {"\u0000", "\u0085", "\u00a0", " \u200a ", "\u200b", "\u200c\u200d", "\u2060\ufeff", "\u3000\u2009", "\t\n"};
        for (String b : blanks) {
            Check.that(Selector.blank(b), "blank: " + escape(b));
            Check.that(sel(b, b, b, null, null, null).isEmpty(), "a selector of blanks is empty: " + escape(b));
            Check.that(Selector.ofString(b).isEmpty(), "within of blanks is empty: " + escape(b));
            Selector withId = sel(b, null, null, null, "send", null);
            Check.that(withId.text == null && !withId.isEmpty(), "a blank text beside a res_id is left out: " + escape(b));
        }
        Check.that(Selector.blank(null) && Selector.blank(""), "null and empty are blank");
        Check.that(!Selector.blank("\u00a0a\u200b"), "a visible character is not blank");
        Check.that(!Selector.blank("\ud83d\udc4d"), "an emoji is not blank");
        Check.eq(Selector.EXACT, sel("\u00a0OK\u200b", null, null, null, null, null).match("OK", "", "", "", ""),
                "a key with a visible character keeps it");
    }

    private static String escape(String s) {
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) sb.append(String.format("\\u%04x", (int) c));
        return sb.toString();
    }

    private static void withinString() {
        Selector w = Selector.ofString("#list");
        Check.eq("list", w.resId, "#name is a res_id");
        Check.that(Selector.ofString("#").isEmpty(), "a prefix needs an id");
        Check.eq("#", Selector.ofString("##").resId, "a literal hash is an id");
        Check.eq("#list", Selector.ofString("##list").resId, "strip only one prefix");
        Check.eq(null, w.text, "and not a text");
        Selector t = Selector.ofString("Recent orders");
        Check.eq("Recent orders", t.text, "anything else is a text");
    }

    private static List<int[]> ordered(List<int[]> nodes) {
        int[] left = new int[nodes.size()];
        int[] top = new int[nodes.size()];
        for (int k = 0; k < nodes.size(); k++) {
            left[k] = nodes.get(k)[0];
            top[k] = nodes.get(k)[1];
        }
        List<int[]> out = new ArrayList<>();
        for (int idx : Selector.readingOrder(left, top)) out.add(nodes.get(idx));
        return out;
    }

    private static void aSeparatorNamesAWholeRow() {
        for (String text : new String[] {"Wi-Fi | On", "Wi-Fi |", " Wi-Fi | ", "| On", " | On"}) {
            Check.that(sel(text, null, null, null, null, null).namesFoldedRow(), "text " + text);
        }
        for (String text : new String[] {"Wi-Fi", "a|b", "|", "Wi-Fi|", "|On"}) {
            Check.that(!sel(text, null, null, null, null, null).namesFoldedRow(), "one label: " + text);
        }
        Check.that(sel(null, null, null, "^Wi-Fi \\|", null, null).namesFoldedRow(), "text_regex with an escaped bar");
        Check.that(sel(null, null, null, "Fi [|] On", null, null).namesFoldedRow(), "text_regex with a bar in brackets");
        Check.that(!sel(null, null, null, "Wi-Fi | On|Off", null, null).namesFoldedRow(), "text_regex with alternatives");
        Check.that(!sel(null, "Wi-Fi | On", null, null, null, null).namesFoldedRow(), "a description is never joined");
    }

    private static void readingOrder() {
        // {left, top}
        List<int[]> nodes = new ArrayList<>(Arrays.asList(
                new int[] {500, 300}, new int[] {0, 900}, new int[] {10, 303}, new int[] {0, 100}));
        Check.eq("0,100 10,303 500,300 0,900", str(ordered(nodes)), "top to bottom, a row left to right");
    }

    /**
     * "Tops within 8 px are one row" is not transitive: (10,6) is level with
     * both (20,0) and (0,12), which are not level with each other. A
     * comparator built on it breaks TimSort ("Comparison method violates its
     * general contract") and gives an order that depends on the input. The
     * rows are formed first instead, so every permutation of the same boxes
     * reads the same.
     */
    private static void readingOrderIsTransitive() {
        List<int[]> tricky = new ArrayList<>(Arrays.asList(new int[] {20, 0}, new int[] {10, 6}, new int[] {0, 12}));
        String want = str(ordered(tricky));
        Check.eq("10,6 20,0 0,12", want, "anchored rows: (20,0),(10,6) one row, (0,12) the next");
        java.util.Random rnd = new java.util.Random(42);
        for (int round = 0; round < 200; round++) {
            List<int[]> nodes = new ArrayList<>();
            int count = 3 + rnd.nextInt(60);
            for (int k = 0; k < count; k++) nodes.add(new int[] {rnd.nextInt(400), rnd.nextInt(120)});
            String first = str(ordered(nodes));
            for (int shuffle = 0; shuffle < 5; shuffle++) {
                Collections.shuffle(nodes, rnd);
                if (!first.equals(str(ordered(nodes)))) {
                    Check.that(false, "reading order depends on the input order: " + first);
                    return;
                }
            }
            Check.that(permutation(ordered(nodes).size(), count), "reading order keeps every box");
        }
        // 3 000 boxes on a few pixels: enough for TimSort to notice a bad comparator.
        List<int[]> many = new ArrayList<>();
        for (int k = 0; k < 3000; k++) many.add(new int[] {rnd.nextInt(1000), rnd.nextInt(40)});
        Check.eq(3000, ordered(many).size(), "large input sorts without a contract violation");
    }

    private static boolean permutation(int got, int want) {
        return got == want;
    }

    private static String str(List<int[]> l) {
        StringBuilder sb = new StringBuilder();
        for (int[] a : l) sb.append(sb.length() > 0 ? " " : "").append(a[0]).append(',').append(a[1]);
        return sb.toString();
    }

    private static void describeNamesKeys() {
        Selector s = new Selector("OK", null, null, null, "confirm", null, Selector.ofString("#dialog"), 2);
        Check.eq("text \"OK\" and res_id \"confirm\" within (res_id \"dialog\") index 2", s.describe(), "describe");
        Selector b = new Selector("Install", null, null, null, null, null, Boolean.FALSE, Boolean.TRUE, null, null);
        Check.eq("text \"Install\" and editable false and clickable true", b.describe(), "describe booleans");
    }

    private static void booleanFiltersDistinguishFalseFromOmitted() {
        Selector omitted = new Selector("Weather", null, null, null, null, null, null, null, null, null);
        Selector notEditable = new Selector("Weather", null, null, null, null, null, Boolean.FALSE, null, null, null);
        Selector onlyEditable = new Selector("Weather", null, null, null, null, null, Boolean.TRUE, null, null, null);
        Selector onlyClickable = new Selector("Weather", null, null, null, null, null, null, Boolean.TRUE, null, null);
        Selector notClickable = new Selector("Weather", null, null, null, null, null, null, Boolean.FALSE, null, null);

        Check.that(!new Selector(null, null, null, null, null, null, Boolean.FALSE, null, null, null).isEmpty(),
                "editable:false alone is a valid selector");
        Check.that(!new Selector(null, null, null, null, null, null, null, Boolean.TRUE, null, null).isEmpty(),
                "clickable:true alone is a valid selector");

        // Omitted matches both editable=true and editable=false, clickable=true and clickable=false.
        Check.eq(Selector.EXACT, omitted.match("Weather", "", "", "", "", true, true), "omitted matches editable+clickable");
        Check.eq(Selector.EXACT, omitted.match("Weather", "", "", "", "", false, false), "omitted matches plain");

        // editable:false excludes editable nodes, editable:true requires them.
        Check.eq(Selector.NONE, notEditable.match("Weather", "", "", "", "", true, true), "editable:false rejects editable");
        Check.eq(Selector.EXACT, notEditable.match("Weather", "", "", "", "", false, true), "editable:false matches non-editable");
        Check.eq(Selector.EXACT, onlyEditable.match("Weather", "", "", "", "", true, false), "editable:true matches editable");
        Check.eq(Selector.NONE, onlyEditable.match("Weather", "", "", "", "", false, true), "editable:true rejects non-editable");

        // clickable:false excludes clickable nodes, clickable:true requires them.
        Check.eq(Selector.EXACT, onlyClickable.match("Weather", "", "", "", "", false, true), "clickable:true matches clickable");
        Check.eq(Selector.NONE, onlyClickable.match("Weather", "", "", "", "", false, false), "clickable:true rejects non-clickable");
        Check.eq(Selector.NONE, notClickable.match("Weather", "", "", "", "", false, true), "clickable:false rejects clickable");
        Check.eq(Selector.EXACT, notClickable.match("Weather", "", "", "", "", false, false), "clickable:false matches non-clickable");

        // Lazy clickable supplier is not called when cheaper filters already failed.
        final int[] calls = {0};
        Check.eq(Selector.NONE, onlyClickable.match("Other", "", "", "", "", false, () -> {
            calls[0]++;
            return true;
        }), "text mismatch short-circuits clickable check");
        Check.eq(0, calls[0], "clickable supplier skipped on text mismatch");
    }
}
