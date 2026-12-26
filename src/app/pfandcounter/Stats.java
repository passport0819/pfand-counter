package app.pfandcounter;

import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Calendar;
import java.util.Iterator;
import java.util.Map;
import java.util.TreeMap;

/**
 * Lifetime numbers for the statistics page. They are counted at the moment something is counted,
 * not taken from the list: a reset clears the list but not these, and "− / remove / change deposit"
 * take back what they undo. Numbers exist only from the version that brought this page on; nothing
 * earlier was kept. Only counts and amounts — no barcodes, no names, no places.
 */
class Stats {
    static final String FILE = "stats.json";

    /** When counting started (or was last reset), in milliseconds. */
    long since;
    // Keep pre-reset rows inert even after a restart or an undo of the list reset (C-011).
    long generation;
    // Aggregate counts and month totals can span many maximum-size rows (C-027).
    long scanned;
    long byHand;
    /** Bottles per deposit amount, and crates per crate amount. */
    final TreeMap<Integer, Long> bottles = new TreeMap<Integer, Long>();
    final TreeMap<Integer, Long> crates = new TreeMap<Integer, Long>();
    /**
     * More pieces of one amount, and more cents in one month, than any use reaches: a file with more
     * is damaged, and the sums would no longer fit a long.
     */
    private static final long MAX_PIECES = 1_000_000_000L, MAX_MONTH = 1_000_000_000_000L;
    /** What a month key looks like: year, then 01 to 12. */
    static final java.util.regex.Pattern MONTH_KEY = java.util.regex.Pattern.compile("\\d{4}-(0[1-9]|1[0-2])");
    /** Amount counted per month, "2026-09" → cents. */
    final TreeMap<String, Long> months = new TreeMap<String, Long>();

    /**
     * `qty` bottles or crates at `cents` each; negative to take back. A barcode read by the camera
     * counts as scanned, everything from a button as by hand.
     */
    void count(boolean fromCamera, boolean crate, int cents, int qty) {
        count(fromCamera, crate, cents, qty, month(System.currentTimeMillis()));
    }

    /**
     * As above, the amount booked on `month` ("2026-11"): taking back a count made before midnight
     * on the last day takes it from the month it was counted in (F-024, 19.11.2026). A month that
     * falls to 0 is dropped, and taking back never makes a month that was not there. What the month
     * no longer holds (undated pieces took it, see countUndated) comes off the newest others.
     */
    void count(boolean fromCamera, boolean crate, int cents, int qty, String month) {
        if (qty == 0) return;
        long change = tally(fromCamera, crate, cents, qty);
        Long was = months.get(month);
        long now = (was == null ? 0 : was) + change;
        if (now > 0) months.put(month, now);
        else if (was != null) months.remove(month);
        takeFromNewest(-now);
    }

    /** Takes `left` cents off the newest months that hold them; nothing when it is 0 or less. */
    private void takeFromNewest(long left) {
        while (left > 0 && !months.isEmpty()) {
            Map.Entry<String, Long> newest = months.lastEntry();
            if (newest.getValue() > left) months.put(newest.getKey(), newest.getValue() - left);
            else months.remove(newest.getKey());
            left -= newest.getValue();
        }
    }

    /** Everything but the months; the cents that really came or went, none for a piece not in here. */
    private long tally(boolean fromCamera, boolean crate, int cents, int qty) {
        if (since == 0) since = System.currentTimeMillis();
        long change = bump(crate ? crates : bottles, cents, qty);
        if (!crate) {
            // Only what really came or went, so both together stay the number of bottles. A row from
            // before bookings were kept may name the wrong kind: what that lacks goes off the other.
            long camera = scanned + (fromCamera ? change : 0), hand = byHand + (fromCamera ? 0 : change);
            scanned = Math.max(0, camera + Math.min(0, hand));
            byHand = Math.max(0, hand + Math.min(0, camera));
        }
        return change * cents;
    }

    /**
     * Pieces of a list saved before months were kept. Taken back, their amount comes off the newest
     * months that hold it: off the running month alone it could only fall to 0, and the months then
     * added up to more than the total (21.12.2026). A new amount for them goes on the newest month.
     */
    private void countUndated(boolean fromCamera, boolean crate, int cents, int qty) {
        if (qty > 0) {
            count(fromCamera, crate, cents, qty,
                    months.isEmpty() ? month(System.currentTimeMillis()) : months.lastKey());
            return;
        }
        takeFromNewest(-tally(fromCamera, crate, cents, qty));
    }

    /** The change made: less than asked when fewer were there. */
    private static long bump(TreeMap<Integer, Long> map, int key, int qty) {
        long was = map.getOrDefault(key, 0L);
        long now = Math.max(0, was + qty);
        if (now > 0) map.put(key, now); else map.remove(key);
        return now - was;
    }

    static String month(long millis) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(millis);
        return String.format(java.util.Locale.ROOT, "%04d-%02d", c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1);
    }

    long bottleCount() {
        long n = 0;
        for (long q : bottles.values()) n += q;
        return n;
    }

    long crateCount() {
        long n = 0;
        for (long q : crates.values()) n += q;
        return n;
    }

    long totalCents() {
        long sum = 0;
        for (Map.Entry<Integer, Long> e : bottles.entrySet()) sum += (long) e.getKey() * e.getValue();
        for (Map.Entry<Integer, Long> e : crates.entrySet()) sum += (long) e.getKey() * e.getValue();
        return sum;
    }

    boolean isEmpty() {
        return bottles.isEmpty() && crates.isEmpty();
    }

    /**
     * Books pieces of a row (`sign` 1) or takes them back (-1), each in its own month and input
     * category. Pieces from before "Clear statistics" are not in these numbers. True when one was.
     */
    boolean adjust(java.util.List<CountSession.Booking> pieces, boolean crate, int cents, int sign) {
        boolean changed = false;
        for (CountSession.Booking b : pieces) {
            if (b.generation != generation) continue;
            if (b.month == null) countUndated(b.camera, crate, cents, sign * b.qty);
            else count(b.camera, crate, cents, sign * b.qty, b.month);
            changed = true;
        }
        return changed;
    }

    void clear() {
        generation++;
        since = System.currentTimeMillis();
        scanned = 0;
        byHand = 0;
        bottles.clear();
        crates.clear();
        months.clear();
    }

    /** False when the numbers did not reach the disk. */
    boolean save(Store store) {
        try {
            JSONObject o = new JSONObject();
            o.put("since", since);
            o.put("generation", generation);
            o.put("scanned", scanned);
            o.put("hand", byHand);
            o.put("bottles", toJson(bottles));
            o.put("crates", toJson(crates));
            JSONObject m = new JSONObject();
            for (Map.Entry<String, Long> e : months.entrySet()) m.put(e.getKey(), e.getValue());
            o.put("months", m);
            return store.write(FILE, o.toString());
        } catch (JSONException e) {
            Log.w(Store.TAG, Store.failure("cannot build stats.json", e));
            return false;
        }
    }

    /** Empty when there are no numbers yet; a damaged file is recovered from its backup (Store.load). */
    static Stats load(Store store) {
        Stats s = store.load(FILE, Stats::parse);
        return s != null ? s : new Stats();
    }

    /** A number no use ever reaches is damage like any other broken one. */
    private static long pieces(JSONObject o, String key, Store.Skipped skipped) {
        long n = o.optLong(key, 0);
        if (n >= 0 && n <= MAX_PIECES) return n;
        skipped.entry();
        return 0;
    }

    /**
     * Store.Parser for stats.json. A broken number is skipped, key or value, and the others load
     * (17.11.2026: a bad value used to cost every entry after it).
     */
    static Stats parse(String raw, Store.Skipped skipped) throws JSONException {
        Stats s = new Stats();
        JSONObject o = new JSONObject(raw);
        s.generation = Math.max(0, o.optLong("generation", 0));
        s.since = Math.max(0, o.optLong("since", 0));
        s.scanned = pieces(o, "scanned", skipped);
        s.byHand = pieces(o, "hand", skipped);
        fromJson(o.optJSONObject("bottles"), s.bottles, skipped);
        fromJson(o.optJSONObject("crates"), s.crates, skipped);
        JSONObject m = o.optJSONObject("months");
        if (m != null) {
            for (Iterator<String> it = m.keys(); it.hasNext(); ) {
                String k = it.next();
                try {
                    // Only "2026-11": a damaged key is dead weight in the file and the backup (F-024).
                    if (!MONTH_KEY.matcher(k).matches()) throw new JSONException("month " + k);
                    long cents = m.getLong(k);
                    if (cents < 0 || cents > MAX_MONTH || m.getDouble(k) != cents) throw new JSONException("amount " + m.optString(k, ""));
                    s.months.put(k, cents);
                } catch (JSONException | RuntimeException e) {
                    skipped.entry();
                }
            }
        }
        return s;
    }

    private static JSONObject toJson(TreeMap<Integer, Long> map) throws JSONException {
        JSONObject o = new JSONObject();
        for (Map.Entry<Integer, Long> e : map.entrySet()) o.put(String.valueOf(e.getKey()), e.getValue());
        return o;
    }

    /** Amount → count; count() keeps only counts above 0, and amounts are never negative. */
    private static void fromJson(JSONObject o, TreeMap<Integer, Long> into, Store.Skipped skipped) {
        if (o == null) return;
        for (Iterator<String> it = o.keys(); it.hasNext(); ) {
            String k = it.next();
            try {
                int cents = Integer.parseInt(k);
                long qty = o.getLong(k);
                if (cents < 0 || cents > CountSession.MAX_CENTS || qty <= 0 || qty > MAX_PIECES || o.getDouble(k) != qty) throw new JSONException("count " + o.optString(k, ""));
                into.put(cents, qty);
            } catch (JSONException | RuntimeException e) {
                skipped.entry();
            }
        }
    }
}
