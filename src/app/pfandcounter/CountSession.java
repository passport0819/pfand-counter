package app.pfandcounter;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * One pile of empties: the lines, their quantities, and the sum — in whole cents. A line is either
 * bottles or crates; crates are counted and listed apart, since a crate is no bottle.
 */
class CountSession {

    /**
     * The most one line can be worth apiece: a crate or an own pack at CrateSheet.MAX_CENTS (bottles
     * are 8, 15 or 25 cents). A stored amount outside 0 … this is damage, not a count (17.11.2026).
     */
    static final int MAX_CENTS = 5000;
    /** Far beyond any pile, and MAX_CENTS × this still fits an int: more is damage. */
    static final int MAX_QTY = 100000;

    /** Tells a real name from a stand-in; MainActivity knows the stand-ins of every language. */
    interface NameCheck {
        boolean isReal(String name);
    }

    /** Without MainActivity's list: only null and blank are no name (as isBetterName). */
    static final NameCheck NOT_BLANK = new NameCheck() {
        @Override public boolean isReal(String name) {
            return name != null && !name.trim().isEmpty();
        }
    };

    /**
     * Where a line's amount came from (18.11.2026), shown under its name: taught by the user, the
     * shipped list, a button by hand, the crate window. Lines saved before have none (null) and
     * show what they showed before.
     */
    static final String LEARNED = "learned", LIST = "list", HAND = "hand", CRATE = "crate";

    /** One of the four, or null for anything else (an older or damaged file). */
    static String origin(String value) {
        return LEARNED.equals(value) || LIST.equals(value) || HAND.equals(value) || CRATE.equals(value)
                ? value : null;
    }

    static class Line {
        final String code;
        String name;
        int cents;
        int qty;
        boolean crate;
        /** LEARNED, LIST, HAND, CRATE, or null for a line saved before origins were kept. */
        String origin;

        Line(String code, String name, int cents, int qty, boolean crate) {
            this.code = code;
            this.name = name;
            this.cents = cents;
            this.qty = qty;
            this.crate = crate;
        }

        int value() {
            return cents * qty;
        }
    }

    private final List<Line> lines = new ArrayList<Line>();

    List<Line> lines() {
        return lines;
    }

    /** Newest line first, so a fresh scan is visible without scrolling. */
    Line add(String code, String name, int cents) {
        return add(code, name, cents, 1, false);
    }

    /** `qty` of one kind at once — a full crate brings its bottles in one tap. */
    Line add(String code, String name, int cents, int qty, boolean crate) {
        return add(code, name, cents, qty, crate, null);
    }

    /** As above; `origin` (LEARNED …) says where the amount came from, the latest count's wins. */
    Line add(String code, String name, int cents, int qty, boolean crate, String origin) {
        for (Line l : lines) {
            if (sameCode(l.code, code) && l.cents == cents && l.crate == crate) {
                l.qty += qty;
                if (isBetterName(name, l.name)) l.name = name;
                if (origin(origin) != null) l.origin = origin;
                lines.remove(l);
                lines.add(0, l);
                return l;
            }
        }
        Line l = new Line(code, name, cents, qty, crate);
        l.origin = origin(origin);
        lines.add(0, l);
        return l;
    }

    /**
     * The same article: equal, or one the 12-digit UPC-A and the other its 13-digit GS1 form with
     * a leading 0 (the camera reads the one, a GS1 QR code gives the other). As DepositRules.otherForm.
     * UPC-E is not expanded to its UPC-A form: an accepted gap, the camera ignores unknown UPC-E.
     */
    static boolean sameCode(String a, String b) {
        if (a == null || b == null) return false;
        if (a.equals(b)) return true;
        if (a.length() == 12 && b.length() == 13) return b.equals("0" + a);
        if (a.length() == 13 && b.length() == 12) return a.equals("0" + b);
        return false;
    }

    /**
     * Null or empty never wins. Callers pass a stand-in ("Unknown product", "Crate") as null,
     * so a stand-in never replaces a real name.
     */
    private static boolean isBetterName(String candidate, String current) {
        return candidate != null && !candidate.isEmpty() && !candidate.equals(current);
    }

    /** A name arriving late from the online lookup. */
    boolean renameCode(String code, String name) {
        boolean touched = false;
        for (Line l : lines) {
            if (sameCode(l.code, code) && isBetterName(name, l.name)) {
                l.name = name;
                touched = true;
            }
        }
        return touched;
    }

    void setDeposit(Line line, int cents, boolean crate) {
        setDeposit(line, cents, crate, NOT_BLANK);
    }

    /** As above; `names` decides which of two folded lines has the real name. */
    void setDeposit(Line line, int cents, boolean crate, NameCheck names) {
        setDeposit(line, cents, crate, names, null);
    }

    /** As above; a new `origin` (the user's choice) when not null. */
    void setDeposit(Line line, int cents, boolean crate, NameCheck names, String origin) {
        line.cents = cents;
        line.crate = crate;
        if (origin(origin) != null) line.origin = origin;
        mergeDuplicates(names);
    }

    void remove(Line line) {
        lines.remove(line);
    }

    /**
     * Changing a deposit value can make two lines identical; fold them back together. The kept
     * line takes the other's name when only that one is real, as add() never lets a stand-in
     * replace a real name (17.11.2026).
     */
    private void mergeDuplicates(NameCheck names) {
        for (int i = 0; i < lines.size(); i++) {
            for (int j = lines.size() - 1; j > i; j--) {
                Line a = lines.get(i), b = lines.get(j);
                if (sameCode(a.code, b.code) && a.cents == b.cents && a.crate == b.crate) {
                    a.qty += b.qty;
                    if (!names.isReal(a.name) && names.isReal(b.name)) a.name = b.name;
                    if (a.origin == null) a.origin = b.origin;
                    lines.remove(j);
                }
            }
        }
    }

    int totalCents() {
        int sum = 0;
        for (Line l : lines) sum += l.value();
        return sum;
    }

    /**
     * "3 × 0,25  ·  2 × 0,15  ·  4 × 0,08": how many bottles at each deposit, highest first, so
     * the list can be checked line by line against the machine's receipt. Crates follow apart,
     * each amount once, as "2 × 1,50 <crateWord>". Empty list → "".
     */
    String breakdown(String crateWord) {
        StringBuilder text = new StringBuilder();
        append(text, perValue(false), "");
        append(text, perValue(true), " " + crateWord);
        return text.toString();
    }

    private Map<Integer, Integer> perValue(boolean crates) {
        Map<Integer, Integer> perValue = new TreeMap<Integer, Integer>(Collections.<Integer>reverseOrder());
        for (Line l : lines) {
            if (l.crate != crates) continue;
            Integer n = perValue.get(l.cents);
            perValue.put(l.cents, (n == null ? 0 : n) + l.qty);
        }
        return perValue;
    }

    private static void append(StringBuilder text, Map<Integer, Integer> perValue, String suffix) {
        for (Map.Entry<Integer, Integer> e : perValue.entrySet()) {
            if (text.length() > 0) text.append("  ·  ");
            text.append(e.getValue()).append(" × ")
                    .append(String.format(Locale.GERMANY, "%.2f", e.getKey() / 100.0)).append(suffix);
        }
    }

    /** Bottles only; crates are counted by crateCount(). */
    int itemCount() {
        int n = 0;
        for (Line l : lines) if (!l.crate) n += l.qty;
        return n;
    }

    int crateCount() {
        int n = 0;
        for (Line l : lines) if (l.crate) n += l.qty;
        return n;
    }

    boolean isEmpty() {
        return lines.isEmpty();
    }

    void clear() {
        lines.clear();
    }

    JSONArray toJson() {
        JSONArray arr = new JSONArray();
        try {
            for (Line l : lines) {
                JSONObject o = new JSONObject();
                o.put("code", l.code);
                o.put("name", l.name == null ? "" : l.name);
                o.put("c", l.cents);
                o.put("q", l.qty);
                if (l.crate) o.put("k", "crate");
                if (l.origin != null) o.put("o", l.origin);
                arr.put(o);
            }
        } catch (JSONException e) {
            Log.w(Store.TAG, "cannot serialise session", e);
        }
        return arr;
    }

    static CountSession fromJson(JSONArray arr) {
        return fromJson(arr, new Store.Skipped("list"));
    }

    /**
     * A line whose amount or count is out of range is left out, not clamped: a clamped line would
     * show a count nobody made. The others load (17.11.2026).
     */
    static CountSession fromJson(JSONArray arr, Store.Skipped skipped) {
        CountSession s = new CountSession();
        if (arr == null) return s;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) {
                skipped.entry("line " + i + ": not an object", null);
                continue;
            }
            String code = o.optString("code", "");
            double cents = o.optDouble("c", Double.NaN);
            // Lists from before the count was stored have no "q": one each, as then.
            double qty = o.has("q") ? o.optDouble("q", Double.NaN) : 1;
            if (code.isEmpty()) {
                skipped.entry("line " + i + ": no code", null);
                continue;
            }
            if (!(cents >= 0 && cents <= MAX_CENTS && cents == Math.rint(cents))) {
                skipped.entry("line " + i + ": amount " + o.optString("c", "missing"), null);
                continue;
            }
            if (!(qty >= 1 && qty <= MAX_QTY && qty == Math.rint(qty))) {
                skipped.entry("line " + i + ": count " + o.optString("q", "missing"), null);
                continue;
            }
            // Lists saved before crates were marked: the crate button's line was called "crate".
            boolean crate = "crate".equals(o.optString("k", "")) || code.equals("crate");
            Line line = new Line(code, o.optString("name", ""), (int) cents, (int) qty, crate);
            // Optional since 18.11.2026: missing or unknown means "not known", never a skipped line.
            line.origin = origin(o.optString("o", ""));
            s.lines.add(line);
        }
        return s;
    }

    /** Store.Parser for the list files (current.json, undo.json); not a JSON array throws. */
    static CountSession parse(String raw, Store.Skipped skipped) throws JSONException {
        return fromJson(new JSONArray(raw), skipped);
    }

    /** False when the list did not reach the disk. */
    boolean save(Store store) {
        String now = toJson().toString();
        boolean ok = store.write("current.json", now);
        written = ok ? now : null;
        return ok;
    }

    /** What save() last wrote, or null; for saveIfChanged(). */
    private String written;

    /**
     * Saves only when the list differs from what save() last wrote (F-029, 19.11.2026): leaving
     * the app used to rewrite the file, and its backup, every time.
     */
    boolean saveIfChanged(Store store) {
        if (written != null && written.equals(toJson().toString())) return true;
        return save(store);
    }

    /** Lines of `code` still called `old` take `name` (F-013 cleanup); true when one changed. */
    boolean renameExact(String code, String old, String name) {
        boolean touched = false;
        for (Line l : lines) {
            if (sameCode(l.code, code) && old.equals(l.name)) {
                l.name = name;
                touched = true;
            }
        }
        return touched;
    }

    /** Empty when there is no list; a damaged one is recovered from its backup (Store.load). */
    static CountSession load(Store store) {
        CountSession s = store.load("current.json", CountSession::parse);
        return s != null ? s : new CountSession();
    }
}
