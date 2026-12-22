package app.pfandcounter;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/** The text of a contribution to the shipped list (Contribution.build), on the laptop JVM. */
public class ContributionTest {
    private static int failed;

    private static void check(String what, boolean ok) {
        if (!ok) {
            failed++;
            System.out.println("FAIL " + what);
        }
    }

    private static final Map<String, DepositRules.Rule> learned = new LinkedHashMap<String, DepositRules.Rule>();
    private static final Map<String, DepositRules.Rule> shipped = new HashMap<String, DepositRules.Rule>();
    private static final Map<String, SavedNames.Entry> saved = new HashMap<String, SavedNames.Entry>();

    private static void learn(String code, int cents, String name, boolean crate, int origin) {
        learned.put(code, new DepositRules.Rule(cents, name, true, crate, origin));
    }

    private static void name(String code, String name, boolean typed) {
        saved.put(code, new SavedNames.Entry(code, name, typed, 1));
    }

    private static Contribution.Text build(boolean extraBuild, boolean ownNames) {
        return Contribution.build(learned, shipped::get, saved::get, extraBuild, ownNames);
    }

    private static void reset() {
        learned.clear();
        shipped.clear();
        saved.clear();
    }

    private static final String A = "4000000000006", B = "4000000000013", C = "4000000000020",
            D = "4000000000037", E = "4000000000044", F = "4000000000051", G = "4000000000068";
    private static final int T = DepositRules.ORIGIN_TAPPED, U = DepositRules.ORIGIN_UNKNOWN,
            S = DepositRules.ORIGIN_SOURCE;

    public static void main(String[] args) {
        Contribution.Text t = build(false, false);
        check("zero entries: only the version line", t.body.equals(Contribution.HEADER + "\n")
                && t.included == 0 && t.total == 0 && t.unconfirmed == 0);
        check("version line", Contribution.HEADER.equals("pfand-counter-contribution 1"));

        // The format, newest first.
        learn(A, 25, "Water", false, T);
        learn(B, 0, "Juice", false, T);
        name(A, "Water", false);
        name(B, "Juice", false);
        t = build(false, false);
        check("lines, newest first", t.body.equals(Contribution.HEADER + "\n" + B + "\t0\tJuice\n" + A + "\t25\tWater\n"));
        check("counts", t.included == 2 && t.total == 2);

        // Names: a database name goes, a typed or unknown one only when ticked.
        reset();
        learn(A, 15, "Typed name", false, T);
        learn(B, 15, "Unknown name", false, T);
        learn(C, 15, "Database name", false, T);
        learn(D, 15, "Edited since", false, T);
        name(A, "Typed name", true);
        name(C, "Database name", false);
        name(D, "Something else", false);
        t = build(false, false);
        check("typed and unknown names stay out", !t.body.contains("Typed") && !t.body.contains("Unknown name")
                && !t.body.contains("Edited") && t.body.contains("Database name") && t.included == 4);
        check("an entry without its name is still sent", t.body.contains(A + "\t15\t\n"));
        t = build(false, true);
        check("ticked: all names", t.body.contains("Typed name") && t.body.contains("Unknown name")
                && t.body.contains("Edited since"));

        // Repeats of the shipped list, crates and odd amounts stay out.
        reset();
        shipped.put(A, new DepositRules.Rule(25, "x", false));
        shipped.put(B, new DepositRules.Rule(25, "x", false));
        learn(A, 25, "", false, T);       // repeats the list
        learn(B, 15, "", false, T);       // says otherwise
        learn(C, 150, "", true, T);       // a crate
        learn(D, 25, "", true, T);        // a crate at a bottle's amount
        learn(E, 40, "", false, T);       // no bottle deposit
        learn("123", 25, "", false, T);   // not a barcode
        t = build(false, false);
        check("only the one that differs", t.body.equals(Contribution.HEADER + "\n" + B + "\t15\t\n")
                && t.total == 1 && t.unconfirmed == 0);

        // Where the amount came from.
        reset();
        learn(A, 25, "Tapped", false, T);
        learn(B, 25, "Old entry", false, U);
        learn(C, 25, "From source", false, S);
        name(A, "Tapped", false);
        name(B, "Old entry", false);
        name(C, "From source", false);
        t = build(false, true);
        check("public build: tapped and older ones", t.total == 2 && t.body.contains(A) && t.body.contains(B)
                && !t.body.contains(C) && t.unconfirmed == 0);
        t = build(true, true);
        check("local build: tapped only", t.total == 1 && t.body.contains(A) && !t.body.contains(B)
                && !t.body.contains(C) && t.unconfirmed == 1);
        learn(D, 25, "Source name", false, T);   // amount tapped later, name never checked
        t = build(true, true);
        check("local build: a name of unknown origin never goes", t.body.contains(D + "\t25\t\n"));

        // Nothing can break a line.
        reset();
        learn(A, 8, " a\tb\nc\r\u0000d\u2028e\u202ef  \u200c g ", false, T);
        t = build(false, true);
        check("cleaned name", t.body.equals(Contribution.HEADER + "\n" + A + "\t8\ta b c d ef \u200c g\n"));
        check("cut without half a character", Contribution.clean(new String(new char[199]).replace('\0', 'x')
                + "\ud83c\udf7a").length() == 199);

        // Very many entries: capped, newest kept, said honestly.
        reset();
        String long60 = new String(new char[60]).replace('\0', 'n');
        for (int i = 0; i < 10_000; i++) learn(ean(i), 25, long60, false, T);
        t = build(false, true);
        check("capped", t.body.length() <= Contribution.MAX_CHARS && t.body.length() > Contribution.MAX_CHARS - 100);
        check("counted: " + t.included + " of " + t.total, t.total == 10_000 && t.included > 500
                && t.included < 10_000 && t.body.split("\n").length == t.included + 1);
        check("the newest first", t.body.startsWith(Contribution.HEADER + "\n" + ean(9999) + "\t"));
        check("whole lines only", t.body.endsWith(long60 + "\n"));
        check("subject names the number", Contribution.subject(t.included).contains(" " + t.included + " "));

        System.out.println(failed == 0 ? "ALL TESTS PASSED" : failed + " FAILED");
        System.exit(failed == 0 ? 0 : 1);
    }

    /** A valid EAN-13 for the number. */
    private static String ean(int i) {
        String d = String.format("4%011d", i);
        int sum = 0;
        for (int k = 0; k < 12; k++) sum += (d.charAt(k) - '0') * (k % 2 == 0 ? 1 : 3);
        return d + (10 - sum % 10) % 10;
    }
}
