package me.hyunseob.droidpod;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

final class GuardRowsTest {
    private static final String BANK = "com.acme.bank", CHAT = "org.example.chat";
    private static final String UI = "com.android.systemui:id/";

    /** A view as {@link GuardRows} sees it. */
    private static final class V {
        final String id, says;
        final int[] b;
        final List<V> kids = new ArrayList<>();
        V parent;
        boolean list, hidden;

        V(String id, String says, int l, int t, int r, int bottom, V... kids) {
            this.id = id;
            this.says = says;
            b = new int[] {l, t, r, bottom};
            for (V k : kids) {
                k.parent = this;
                this.kids.add(k);
            }
        }

        V list() {
            list = true;
            return this;
        }

        V hide() {
            hidden = true;
            return this;
        }
    }

    private static int reads;

    private static final GuardRows.Tree<V> TREE = new GuardRows.Tree<V>() {
        @Override public String id(V n) { return n.id; }
        @Override public List<String> says(V n) { reads++; return Arrays.asList(n.says); }
        @Override public V parent(V n) { return n.parent; }
        @Override public List<V> children(V n) { return n.kids; }
        @Override public boolean scrolls(V n) { return n.list; }
        @Override public boolean visible(V n) { return !n.hidden; }
        @Override public int[] bounds(V n) { return n.b; }
        @Override public boolean small(V n) { return (n.b[2] - n.b[0]) * (n.b[3] - n.b[1]) <= 320 * 470 / 2; }
    };

    private static V text(String s, int top) {
        return new V("android:id/text", s, 20, top, 280, top + 10);
    }

    private static V row(String id, int top, String... says) {
        V[] kids = new V[says.length];
        for (int i = 0; i < says.length; i++) kids[i] = text(says[i], top + 10 * i);
        return new V(id, "", 10, top, 290, top + 40, kids);
    }

    private static V shade(V... rows) {
        return new V("", "", 0, 0, 320, 470,
                new V(UI + "notification_stack_scroller", "", 5, 0, 300, 470, rows).list());
    }

    private static GuardRows.Shown said(String pkg, String title, String body) {
        GuardRows.Shown s = new GuardRows.Shown(pkg);
        GuardText.add(s.titles, title);
        GuardText.add(s.bodies, body);
        s.clearable = true;
        return s;
    }

    private static GuardRows.Shown withheld(String pkg) {
        GuardRows.Shown s = said(pkg, "Acme Bank", "Sensitive notification content hidden");
        s.withheld = true;
        return s;
    }

    private static GuardRows<V> rows(GuardRows.Shown... all) {
        return new GuardRows<>(TREE, GuardRows.Known.of(Arrays.asList(all), BANK::equals));
    }

    static void run() {
        wholeRow();
        sharedWords();
        groups();
        otherRowNames();
        withheldText();
        listenerAway();
        samsungBrief();
        touches();
        clearAll();
        anotherDroidPod();
    }

    private static void wholeRow() {
        GuardRows<V> rows = rows(said(BANK, "Card payment", "Your code is 482913"), said(CHAT, "Ann", "See you at noon"));
        V pay = new V("android:id/action0", "Pay", 20, 40, 60, 50);
        V bank = row(GuardRows.ROW, 0, "Acme Bank", "Card payment", "Your code is 482913");
        bank.kids.add(pay);
        pay.parent = bank;
        V chat = row(GuardRows.ROW, 50, "Ann", "See you at noon", "Reply");
        V shade = shade(bank, chat);
        Check.that(rows.covers(bank), "the row of a protected app");
        Check.that(!rows.covers(chat), "another app's row");
        Check.that(!rows.covers(shade.kids.get(0)) && !rows.covers(shade), "never the shade itself");
        Check.eq(GuardRows.Reach.ROW, rows.of(pay), "a button in it");
        Check.eq(GuardRows.Reach.NOTHING, rows.of(chat.kids.get(2)), "a button in another row");
        for (V k : bank.kids) k.hidden = true;
        Check.that(rows(said(BANK, "Card payment", "x")).covers(bank), "texts that are scrolled away still tell whose row it is");

        reads = 0;
        for (int i = 0; i < 100; i++) rows.covers(bank);
        Check.eq(0, reads, "a row is judged once per look");
        GuardRows<V> idle = rows(said(CHAT, "Ann", "See you at noon"));
        idle.covers(chat);
        idle.of(chat);
        idle.at(shade, 100, 60);
        Check.eq(0, reads, "nothing is read while no protected app has a notification");
    }

    private static void sharedWords() {
        GuardRows<V> rows = rows(said(BANK, "Ann", "Your messages are waiting for you"),
                said(CHAT, "Ann", "See you at noon"), said(CHAT, "Three new", "Lunch?"));
        Check.that(!rows.covers(row(GuardRows.ROW, 0, "Ann", "See you at noon")), "the same person writes in another app");
        Check.that(!rows.covers(row(GuardRows.ROW, 0, "Messages", "Three new", "Lunch?")), "an app named like a word in it");
        Check.that(rows.covers(row(GuardRows.ROW, 0, "Ann", "Your messages are waiting for you")), "the protected one");
        Check.that(rows.covers(row(GuardRows.ROW, 0, "Ann", "4711")), "one that could be either");
        GuardRows<V> twins = rows(said(BANK, "Ann", "Hi there"), said(CHAT, "Ann", "Hi there"));
        Check.that(twins.covers(row(GuardRows.ROW, 0, "Ann", "Hi there")), "the same in both");
    }

    private static void groups() {
        GuardRows<V> rows = rows(said(BANK, "Card payment", "50,000 won"), said(CHAT, "Ann", "See you at noon"));
        V open = row(GuardRows.ROW, 10, "Ann", "See you at noon");
        V mine = row(GuardRows.ROW, 20, "Card payment", "50,000 won");
        V group = new V(GuardRows.ROW, "Social", 10, 0, 290, 60, open, mine);
        shade(group);
        Check.that(rows.covers(group), "a group with one in it");
        Check.eq(GuardRows.Reach.ROW, rows.of(open.kids.get(0)), "the group is one row to a swipe");
    }

    private static void otherRowNames() {
        GuardRows<V> rows = rows(said(BANK, "Card payment", "50,000 won"));
        V mine = row(UI + "sec_row", 0, "Card payment", "50,000 won"), other = row(UI + "sec_row", 50, "Ann", "Hi");
        shade(mine, other);
        Check.that(rows.covers(mine) && !rows.covers(other), "a maker that names its rows otherwise");

        V footer = row(UI + "footer", 100, "Card payment");
        shade(row(GuardRows.ROW, 0, "Ann", "Hi"), footer);
        Check.that(!rows.covers(footer), "where rows have their name, nothing else is one");

        V tiles = row(UI + "page", 0, "Card payment");
        new V(UI + "qs_pager", "", 0, 0, 320, 200, tiles).list();
        Check.that(!rows.covers(tiles), "Quick Settings are not a notification");

        V all = new V("", "", 0, 0, 320, 470, text("Card payment", 10));
        new V("", "", 0, 0, 320, 470, all).list();
        Check.that(!rows.covers(all), "a page that fills the screen is not a row");

        V player = row(GuardRows.PLAYER, 0, "Card payment", "50,000 won");
        Check.that(rows.covers(player), "the player of a protected app");
    }

    private static void withheldText() {
        GuardRows<V> rows = rows(withheld(BANK), said(CHAT, "Ann", "See you at noon"));
        V bank = row(GuardRows.ROW, 0, "\u2022", "now", "Card payment", "Your code is 482913");
        V chat = row(GuardRows.ROW, 50, "Ann", "See you at noon");
        V other = row(GuardRows.ROW, 100, "Ann", "Your parcel is here");
        V shelf = row(UI + "notificationShelf", 150, "");
        shade(bank, chat, other, shelf);
        Check.that(rows.covers(bank), "the text Android withheld");
        Check.that(!rows.covers(chat), "a notification that is known to be another app's");
        Check.that(rows.covers(other), "a title alone does not tell whose it is");
        Check.that(!rows.covers(shelf), "what is no row");
        Check.that(!rows.covers(row(GuardRows.PLAYER, 0, "Song", "Singer")), "a player shows no codes");
        Check.that(GuardRows.Known.of(Arrays.asList(withheld(BANK)), BANK::equals).hidden.isEmpty(),
                "the app's name and Android's notice are no secret");

        V heading = new V(GuardRows.ROW, "Chat", 10, 0, 290, 60, row(GuardRows.ROW, 10, "Ann", "See you at noon"));
        Check.that(!rows.covers(heading), "a group is known by what is in it");
        heading.kids.add(row(GuardRows.ROW, 30, "Card payment", "Your code is 482913"));
        Check.that(rows(withheld(BANK), said(CHAT, "Ann", "See you at noon")).covers(heading), "and only by all of it");

        GuardRows<V> plain = rows(withheld(CHAT), said(CHAT, "Ann", "See you at noon"));
        Check.that(!plain.covers(bank), "a withheld one of an app nobody protects changes nothing");
        V sec = row(UI + "sec_row", 0, "Card payment", "Your code is 482913");
        shade(sec);
        Check.that(rows.covers(sec), "also where rows are named otherwise");
    }

    /** Android has not connected the listener: what is up now may be anybody's. */
    private static void listenerAway() {
        V bank = row(GuardRows.ROW, 0, "Card payment", "Your code is 482913"), chat = row(GuardRows.ROW, 50, "Ann", "See you at noon");
        V clear = new V(UI + "dismiss_text", "Clear all", 200, 200, 280, 220);
        V shade = shade(bank, chat, clear);
        GuardRows<V> fresh = new GuardRows<>(TREE, GuardRows.Known.unsure(new ArrayList<>(), BANK::equals));
        Check.that(fresh.covers(bank) && fresh.covers(chat) && !fresh.isPlain(bank), "nothing is known in a new process");
        Check.eq(GuardRows.Reach.ROW, fresh.at(shade, 100, 20), "a touch on one");
        Check.eq(GuardRows.Reach.CLEAR_ALL, fresh.of(clear), "it may dismiss a protected one");
        Check.that(!fresh.covers(clear) && !fresh.covers(shade.kids.get(0)), "only rows");
        Check.that(fresh.isUnsure() && !rows(withheld(BANK)).isUnsure(), "a refusal tells the two apart");

        GuardRows<V> later = new GuardRows<>(TREE, GuardRows.Known.unsure(Arrays.asList(said(CHAT, "Ann", "See you at noon")), BANK::equals));
        Check.that(later.covers(bank) && !later.covers(chat), "one that is known to be another app's stays usable");
    }

    private static void samsungBrief() {
        V code = new V(UI + "verification_code", "4829", 200, 10, 280, 30);
        V brief = new V(UI + "noti_morph_view", "", 20, 5, 300, 45, text("Acme Bank", 10), text("Your code is 4829", 20), code);
        V window = new V("", "", 0, 0, 320, 50, brief);
        GuardRows<V> hidden = rows(withheld(BANK), said(CHAT, "Ann", "See you at noon"));
        Check.that(hidden.covers(brief), "Samsung's pop-up may show the code that Android kept from DroidPod");
        Check.eq(GuardRows.Reach.ROW, hidden.of(code), "a tap on the code opens the protected app");
        Check.eq(GuardRows.Reach.ROW, hidden.at(window, 240, 20), "and so does a touch");
        Check.that(rows(said(BANK, "Acme Bank", "Your code is 4829")).covers(brief), "a known text covers all of it, the code too");
        V chat = new V(UI + "noti_morph_view", "", 20, 5, 300, 45, text("Ann", 10), text("See you at noon", 20));
        Check.that(!hidden.covers(chat), "another app's pop-up works as usual");
    }

    private static void touches() {
        GuardRows<V> rows = rows(said(BANK, "Card payment", "50,000 won"), said(CHAT, "Ann", "Hi"));
        V bank = row(GuardRows.ROW, 100, "Card payment", "50,000 won"), chat = row(GuardRows.ROW, 150, "Ann", "Hi");
        V shade = shade(bank, chat);
        Check.eq(GuardRows.Reach.ROW, rows.at(shade, 100, 120), "on the row");
        Check.eq(GuardRows.Reach.ROW, rows.at(shade, 7, 120), "beside it, where the list takes a swipe for it");
        Check.eq(GuardRows.Reach.NOTHING, rows.at(shade, 310, 120), "beside the list");
        Check.eq(GuardRows.Reach.NOTHING, rows.at(shade, 100, 160), "on another row");
        Check.eq(GuardRows.Reach.NOTHING, rows.at(shade, 100, 145), "between them");
        bank.hide();
        Check.eq(GuardRows.Reach.NOTHING, rows.at(shade, 100, 120), "behind the open Quick Settings");
    }

    private static void clearAll() {
        V clear = new V(UI + "dismiss_text", "Clear all", 200, 200, 280, 220);
        V button = new V("", "", 190, 190, 290, 230, clear);
        V shade = shade(row(GuardRows.ROW, 0, "Ann", "Hi"), button);
        GuardRows<V> rows = rows(said(BANK, "Card payment", "50,000 won"));
        Check.eq(GuardRows.Reach.CLEAR_ALL, rows.of(clear), "also while the protected row is scrolled away");
        Check.eq(GuardRows.Reach.CLEAR_ALL, rows.of(button), "the button around the text");
        Check.eq(GuardRows.Reach.CLEAR_ALL, rows.at(shade, 240, 210), "a touch on it");
        Check.eq(GuardRows.Reach.NOTHING, rows.of(shade.kids.get(0)), "scrolling the list");
        Check.that(!rows.covers(clear), "it can still be read");
        GuardRows.Shown stays = said(BANK, "Card payment", "50,000 won");
        stays.clearable = false;
        Check.eq(GuardRows.Reach.NOTHING, rows(stays).of(clear), "it leaves a running one alone");
        Check.eq(GuardRows.Reach.NOTHING, rows(said(CHAT, "Ann", "Hi")).of(clear), "nothing protected is up");
    }

    /** A plain one: its row is out of reach, a picture may show it, and its words are only words elsewhere. */
    private static void anotherDroidPod() {
        GuardRows.Shown status = said(BANK, "DroidPod", "Serving MCP over Tailscale Funnel.");
        status.plain = true;
        status.clearable = false;
        GuardRows<V> rows = rows(status, said(CHAT, "Ann", "See you at noon"));
        V mine = row(GuardRows.ROW, 0, "\u2022", "DroidPod", "Serving MCP over Tailscale Funnel."), chat = row(GuardRows.ROW, 50, "Ann", "See you at noon");
        V mail = row(GuardRows.ROW, 100, "Mail", "3 new messages: DroidPod release, Lunch");
        V clear = new V(UI + "dismiss_text", "Clear all", 200, 200, 280, 220);
        shade(mine, chat, mail, clear);
        Check.that(rows.covers(mine) && rows.isPlain(mine), "its row");
        Check.eq(GuardRows.Reach.ROW, rows.of(mine.kids.get(1)), "a tap on it");
        Check.that(!rows.covers(chat) && !rows.covers(mail), "rows of others, also with its name in a longer text");
        Check.eq(GuardRows.Reach.NOTHING, rows.of(clear), "it is not dismissed with the others");
        GuardRows.Known known = GuardRows.Known.of(Arrays.asList(status), BANK::equals);
        Check.that(known != GuardRows.Known.NOTHING && known.hidden.isEmpty(), "nothing it says is hidden elsewhere");

        // Where only one of the two is to be seen, whatever it is stays hidden.
        for (V half : new V[] {row(GuardRows.ROW, 0, "DroidPod", "Stop"), row(GuardRows.ROW, 0, "Serving MCP over Tailscale Funnel.")}) {
            Check.that(rows.covers(half) && !rows.isPlain(half), "only " + half.kids.get(0).says);
        }
        V entry = row("", 0, "DroidPod", "9 hr", "Stop");
        new V("", "", 0, 0, 320, 470, entry).list();
        Check.that(rows.covers(entry) && !rows.isPlain(entry), "its entry in the list of active apps, with the button that stops it");
        Check.eq(GuardRows.Reach.ROW, rows.of(entry.kids.get(2)), "that button");

        // Next to anything of its own that is not plain, and next to a protected app's.
        GuardRows.Shown other = said(BANK, "Update 9.9 is available", "Tap to install");
        GuardRows<V> two = rows(status, other, said(CHAT, "Ann", "See you at noon"));
        V update = row(GuardRows.ROW, 20, "Update 9.9 is available", "Tap to install");
        Check.that(two.covers(update) && !two.isPlain(update), "another notification of its app");
        V group = new V(GuardRows.ROW, "DroidPod", 10, 0, 290, 60, row(GuardRows.ROW, 10, "DroidPod", "Serving MCP over Tailscale Funnel."),
                row(GuardRows.ROW, 20, "Ann", "See you at noon"));
        Check.that(two.covers(group) && two.isPlain(group), "a group of plain ones and other apps'");
        group.kids.add(update);
        update.parent = group;
        two = rows(status, other, said(CHAT, "Ann", "See you at noon"));
        Check.that(two.covers(group) && !two.isPlain(group), "a group with one that is not");
        group.kids.set(2, row(GuardRows.ROW, 20, "Card payment", "Your code is 482913"));
        Check.that(!two.isPlain(group), "a group with one nobody knows");
        GuardRows<V> named = rows(status, said(BANK, "DroidPod 9.9 is available", "Tap to install"));
        Check.that(named.covers(mine) && !named.isPlain(mine), "while its name is a part of what is hidden");
        V code = row(GuardRows.ROW, 0, "Card payment", "Your code is 482913");
        GuardRows<V> kept = rows(status, withheld(BANK));
        Check.that(kept.covers(code) && !kept.isPlain(code), "a code Android kept from DroidPod");
        Check.that(kept.covers(mine) && kept.isPlain(mine), "beside such a one");

        V many = row(GuardRows.ROW, 0, "DroidPod", "Serving MCP over Tailscale Funnel.");
        for (int i = 0; i < 1500; i++) many.kids.add(text("", 0));
        Check.that(rows.covers(many) && !rows.isPlain(many), "one that cannot be read to its end");
    }
}
