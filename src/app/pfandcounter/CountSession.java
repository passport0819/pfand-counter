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

    /**
     * Part of a row: how many pieces were counted in which month, by camera or by hand, and in which
     * period of the statistics (C-011). A null month: from a list saved before this was kept.
     */
    static final class Booking {
        final String month;
        final boolean camera;
        final long generation;
        final int qty;

        Booking(String month, boolean camera, long generation, int qty) {
            this.month = month;
            this.camera = camera;
            this.generation = generation;
            this.qty = qty;
        }

        boolean same(Booking b) {
            return java.util.Objects.equals(month, b.month) && camera == b.camera && generation == b.generation;
        }
    }

    static class Line {
        final String code;
        String name;
        int cents;
        int qty;
        boolean crate;
        /** LEARNED, LIST, HAND, CRATE, or null for a line saved before origins were kept. */
        String origin;
        /** Newest last. For the user it stays one row; pieces not covered here are the oldest. */
        private final List<Booking> bookings = new ArrayList<Booking>();

        /** Every piece of the row, oldest booking first. */
        List<Booking> bookings() {
            int rest = qty;
            for (Booking b : bookings) rest -= b.qty;
            List<Booking> all = new ArrayList<Booking>(bookings);
            if (rest > 0) all.add(0, new Booking(null, isNumber(code), 0, rest));
            return all;
        }

        private void book(Booking b) {
            if (b.month == null) return;
            int n = b.qty, last = bookings.size() - 1;
            // Only with the newest: joining an earlier one would change which piece goes first.
            if (last >= 0 && bookings.get(last).same(b)) n += bookings.remove(last).qty;
            bookings.add(new Booking(b.month, b.camera, b.generation, n));
        }

        /** One more by "+": booked now, by camera or hand as the newest piece was. Null at the row's limit. */
        Booking plus(String month, long generation) {
            List<Booking> all = bookings();
            boolean camera = all.isEmpty() ? isNumber(code) : all.get(all.size() - 1).camera;
            if (!increase(1)) return null;
            Booking b = new Booking(month, camera, generation, 1);
            book(b);
            return b;
        }

        /** Takes `amount` pieces off, the newest first, and tells where they were booked. */
        List<Booking> take(int amount) {
            List<Booking> all = bookings(), taken = new ArrayList<Booking>();
            for (int i = all.size() - 1; i >= 0 && amount > 0; i--) {
                Booking b = all.get(i);
                int n = Math.min(amount, b.qty);
                if (b.month != null) {
                    bookings.remove(b);
                    if (n < b.qty) bookings.add(new Booking(b.month, b.camera, b.generation, b.qty - n));
                }
                taken.add(new Booking(b.month, b.camera, b.generation, n));
                qty -= n;
                amount -= n;
            }
            return taken;
        }

        Line(String code, String name, int cents, int qty, boolean crate) {
            this.code = code;
            this.name = name;
            this.cents = cents;
            this.qty = qty;
            this.crate = crate;
        }

        // Reject the whole addition, including a full pack, rather than losing part on reload (C-027).
        boolean increase(int amount) {
            if (amount <= 0 || amount > MAX_QTY - qty) return false;
            qty += amount;
            return true;
        }

        int value() {
            return cents * qty;
        }
    }

    /** A barcode; the buttons' rows are "manual-…", "crate" and "pack:…". */
    static boolean isNumber(String code) {
        return digits(code, 1, Integer.MAX_VALUE);
    }

    /**
     * Only 0 to 9, and between `min` and `max` of them. By hand, not by a regular expression: asked
     * for every entry of the learned list at every start, it took a third of the time to read that.
     */
    static boolean digits(String s, int min, int max) {
        if (s == null || s.length() < min || s.length() > max) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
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
        return add(code, name, cents, qty, crate, origin, null, false, 0);
    }

    Line add(String code, String name, int cents, int qty, boolean crate, String origin,
             String month, boolean camera, long generation) {
        return add(code, name, cents, qty, crate, origin, month, camera, generation, NOT_BLANK);
    }

    /** `names` tells the user's own name on a button's row from a stand-in. */
    Line add(String code, String name, int cents, int qty, boolean crate, String origin,
             String month, boolean camera, long generation, NameCheck names) {
        if (qty <= 0 || qty > MAX_QTY) return null;
        for (Line l : lines) {
            if (sameCode(l.code, code) && l.cents == cents && l.crate == crate) {
                if (!l.increase(qty)) return null;
                l.book(new Booking(month, camera, generation, qty));
                // A button's row is named once: its next tap must not undo the user's own name (21.12.2026).
                boolean button = !isNumber(code) && names.isReal(l.name);
                if (!button && isBetterName(name, l.name)) l.name = name;
                if (origin(origin) != null) l.origin = origin;
                lines.remove(l);
                lines.add(0, l);
                return l;
            }
        }
        Line l = new Line(code, name, cents, qty, crate);
        l.origin = origin(origin);
        l.book(new Booking(month, camera, generation, qty));
        lines.add(0, l);
        return l;
    }

    // Check both parts of a full crate before touching either row (C-027).
    boolean fits(String code, int cents, int qty, boolean crate) {
        if (qty <= 0 || qty > MAX_QTY) return false;
        for (Line l : lines) {
            if (sameCode(l.code, code) && l.cents == cents && l.crate == crate) return qty <= MAX_QTY - l.qty;
        }
        return true;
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
    boolean setDeposit(Line line, int cents, boolean crate, NameCheck names, String origin) {
        line.cents = cents;
        line.crate = crate;
        if (origin(origin) != null) line.origin = origin;
        return mergeDuplicates(names);
    }

    void remove(Line line) {
        lines.remove(line);
    }

    /**
     * Changing a deposit value can make two lines identical; fold them back together. The kept
     * line takes the other's name when only that one is real, as add() never lets a stand-in
     * replace a real name (17.11.2026).
     */
    private boolean mergeDuplicates(NameCheck names) {
        boolean merged = true;
        for (int i = 0; i < lines.size(); i++) {
            for (int j = lines.size() - 1; j > i; j--) {
                Line a = lines.get(i), b = lines.get(j);
                if (sameCode(a.code, b.code) && a.cents == b.cents && a.crate == b.crate) {
                    // Both lines were already counted. Keep them separate if combining would lose items (C-027).
                    if (!a.increase(b.qty)) {
                        merged = false;
                        continue;
                    }
                    a.bookings.addAll(0, b.bookings); // b is the older row; the sort puts the newest last
                    a.bookings.sort(java.util.Comparator.comparingLong((Booking x) -> x.generation)
                            .thenComparing(x -> x.month));
                    if (!names.isReal(a.name) && names.isReal(b.name)) a.name = b.name;
                    if (a.origin == null) a.origin = b.origin;
                    lines.remove(j);
                }
            }
        }
        return merged;
    }

    // Each line fits an int, but their sum need not (C-027).
    long totalCents() {
        long sum = 0;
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

    private Map<Integer, Long> perValue(boolean crates) {
        Map<Integer, Long> perValue = new TreeMap<Integer, Long>(Collections.<Integer>reverseOrder());
        for (Line l : lines) {
            if (l.crate != crates) continue;
            Long n = perValue.get(l.cents);
            perValue.put(l.cents, (n == null ? 0 : n) + l.qty);
        }
        return perValue;
    }

    private static void append(StringBuilder text, Map<Integer, Long> perValue, String suffix) {
        for (Map.Entry<Integer, Long> e : perValue.entrySet()) {
            if (text.length() > 0) text.append("  ·  ");
            text.append(e.getValue()).append(" × ")
                    .append(String.format(Locale.GERMANY, "%.2f", e.getKey() / 100.0)).append(suffix);
        }
    }

    /** Bottles only; crates are counted by crateCount(). */
    long itemCount() {
        long n = 0;
        for (Line l : lines) if (!l.crate) n += l.qty;
        return n;
    }

    long crateCount() {
        long n = 0;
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
                // A former crate may now be a bottle despite its old button code (C-010).
                o.put("k", l.crate ? "crate" : "bottle");
                JSONArray booked = new JSONArray();
                for (Booking b : l.bookings) {
                    JSONObject x = new JSONObject();
                    x.put("month", b.month);
                    x.put("camera", b.camera);
                    x.put("generation", b.generation);
                    x.put("q", b.qty);
                    booked.put(x);
                }
                if (booked.length() > 0) o.put("booked", booked);
                if (l.origin != null) o.put("o", l.origin);
                arr.put(o);
            }
        } catch (JSONException e) {
            Log.w(Store.TAG, Store.failure("cannot serialise session", e));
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
                skipped.entry();
                continue;
            }
            String code = o.optString("code", "");
            double cents = o.optDouble("c", Double.NaN);
            // Lists from before the count was stored have no "q": one each, as then.
            double qty = o.has("q") ? o.optDouble("q", Double.NaN) : 1;
            if (code.isEmpty()) {
                skipped.entry();
                continue;
            }
            if (!(cents >= 0 && cents <= MAX_CENTS && cents == Math.rint(cents))) {
                skipped.entry();
                continue;
            }
            if (!(qty >= 1 && qty <= MAX_QTY && qty == Math.rint(qty))) {
                skipped.entry();
                continue;
            }
            // Lists saved before crates were marked: the crate button's line was called "crate".
            boolean crate = o.has("k") ? "crate".equals(o.optString("k", "")) : code.equals("crate");
            Line line = new Line(code, o.optString("name", ""), (int) cents, (int) qty, crate);
            // Optional since 18.11.2026: missing or unknown means "not known", never a skipped line.
            line.origin = origin(o.optString("o", ""));
            readBookings(o.optJSONArray("booked"), line);
            s.lines.add(line);
        }
        return s;
    }

    /** Damaged bookings never cost the row: what they do not cover counts as booked by an older version. */
    private static void readBookings(JSONArray booked, Line line) {
        long left = line.qty;
        for (int i = 0; booked != null && i < booked.length(); i++) {
            JSONObject b = booked.optJSONObject(i);
            if (b == null) continue;
            String month = b.optString("month", "");
            long n = b.optLong("q", 0);
            if (n < 1 || n > left || !Stats.MONTH_KEY.matcher(month).matches()) continue;
            left -= n;
            line.book(new Booking(month, b.optBoolean("camera", false),
                    Math.max(0, b.optLong("generation", 0)), (int) n));
        }
    }

    /** Store.Parser for the list files (current.json, undo.json); not a JSON array throws. */
    static CountSession parse(String raw, Store.Skipped skipped) throws JSONException {
        CountSession s = fromJson(new JSONArray(raw), skipped);
        // On the disk like this already: leaving the app without a change writes nothing (saveIfChanged).
        if (skipped.count == 0 && !skipped.fromBackup()) s.written = raw;
        return s;
    }

    /** False when the list did not reach the disk. */
    boolean save(Store store) {
        return save(store, toJson().toString());
    }

    private boolean save(Store store, String now) {
        boolean ok = store.write("current.json", now);
        written = ok ? now : null;
        return ok;
    }

    /** What the file holds (loaded or written by save()), or null; for saveIfChanged(). */
    private String written;

    /**
     * Saves only when the list differs from what save() last wrote (F-029, 19.11.2026): leaving
     * the app used to rewrite the file, and its backup, every time.
     */
    boolean saveIfChanged(Store store) {
        String now = toJson().toString();
        return now.equals(written) || save(store, now);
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
        if (s != null) return s;
        CountSession none = new CountSession();
        none.written = none.toJson().toString(); // nothing counted and no file: nothing to write either
        return none;
    }
}
