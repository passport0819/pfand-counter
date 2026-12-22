package app.pfandcounter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * The text a user may send to the project so that the shipped list grows. The app sends nothing
 * itself: MainActivity hands this text to the mail app.
 *
 *   pfand-counter-contribution 1
 *   <code><TAB><cents><TAB><name, may be empty>
 *
 * What goes in: learned bottle and can amounts (0, 8, 15, 25 cents), newest first. What stays out:
 * crate labels, entries that only repeat the shipped list, amounts no tap confirmed (the optional
 * extra source of a local build), and names, unless a product database gave them or the user asks
 * for the others too. Free of Android types, so a laptop test can run it.
 */
final class Contribution {
    static final String HEADER = "pfand-counter-contribution 1";
    static final String ADDRESS = "pfand-counter@tuta.com";
    /**
     * Characters of one message at most, about a thousand entries. An intent carries about 1 MB
     * (two bytes a character, shared with everything else in flight), and mail apps may cut
     * earlier still.
     */
    static final int MAX_CHARS = 50_000;

    static final class Text {
        final String body;
        /** Entries in `body`. */
        final int included;
        /** Entries that qualify; more than `included` when the message is full. */
        final int total;
        /** Left out because nothing says the user chose the amount (local build only). */
        final int unconfirmed;

        Text(String body, int included, int total, int unconfirmed) {
            this.body = body;
            this.included = included;
            this.total = total;
            this.unconfirmed = unconfirmed;
        }
    }

    private Contribution() {
    }

    static String subject(int entries) {
        // The number lets the project see whether a mail app cut the text.
        return "Pfand Counter list: " + entries + " entries";
    }

    /**
     * @param learned    as DepositRules.learnedList gives it, oldest first
     * @param shipped    what the shipped list says for a code, or null
     * @param saved      the saved name of a code (SavedNames.get), or null
     * @param extraBuild the build has an extra source: then an amount or name of unknown origin
     *                   may come from it and never goes out
     * @param ownNames   the user ticked "include names I typed"
     */
    static Text build(Map<String, DepositRules.Rule> learned, Function<String, DepositRules.Rule> shipped,
                      Function<String, SavedNames.Entry> saved, boolean extraBuild, boolean ownNames) {
        List<Map.Entry<String, DepositRules.Rule>> newestFirst =
                new ArrayList<Map.Entry<String, DepositRules.Rule>>(learned.entrySet());
        Collections.reverse(newestFirst);
        StringBuilder body = new StringBuilder(HEADER).append('\n');
        int included = 0, total = 0, unconfirmed = 0;
        boolean full = false;
        for (Map.Entry<String, DepositRules.Rule> e : newestFirst) {
            DepositRules.Rule r = e.getValue();
            String code = LearnedBackup.normalized(e.getKey());
            if (code == null || r.crate || !isDeposit(r.cents)) continue;
            DepositRules.Rule listed = shipped.apply(e.getKey());
            if (listed != null && !listed.crate && listed.cents == r.cents) continue;
            if (r.origin == DepositRules.ORIGIN_SOURCE) continue;
            if (extraBuild && r.origin != DepositRules.ORIGIN_TAPPED) {
                unconfirmed++;
                continue;
            }
            total++;
            if (full) continue;
            String name = clean(r.name);
            SavedNames.Entry kept = saved.apply(e.getKey());
            boolean known = kept != null && clean(kept.name).equals(name);
            boolean fromDatabase = known && !kept.typed;
            boolean mayAdd = ownNames && (known || !extraBuild);
            if (!fromDatabase && !mayAdd) name = "";
            String line = code + '\t' + r.cents + '\t' + name + '\n';
            if (body.length() + line.length() > MAX_CHARS) {
                full = true;   // the newest ones are in; no gaps further down
                continue;
            }
            body.append(line);
            included++;
        }
        return new Text(body.toString(), included, total, unconfirmed);
    }

    private static boolean isDeposit(int cents) {
        return cents == DepositRules.NONE || cents == DepositRules.REUSABLE_SMALL
                || cents == DepositRules.REUSABLE || cents == DepositRules.SINGLE_USE;
    }

    /**
     * One field of one line: tabs, line breaks and other control characters become spaces,
     * invisible direction marks go (the joiners some scripts need stay).
     */
    static String clean(String name) {
        if (name == null) return "";
        StringBuilder b = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            int type = Character.getType(c);
            if (type == Character.FORMAT && c != '\u200c' && c != '\u200d') continue;
            boolean space = Character.isISOControl(c) || Character.isSpaceChar(c);
            if (!space) b.append(c);
            else if (b.length() > 0 && b.charAt(b.length() - 1) != ' ') b.append(' ');
        }
        if (b.length() > SavedNames.MAX_NAME) {
            b.setLength(SavedNames.MAX_NAME);
            if (Character.isHighSurrogate(b.charAt(b.length() - 1))) b.setLength(b.length() - 1);
        }
        return b.toString().trim();
    }
}
