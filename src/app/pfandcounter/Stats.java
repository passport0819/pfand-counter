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
    int scanned;
    int byHand;
    /** Bottles per deposit amount, and crates per crate amount. */
    final TreeMap<Integer, Integer> bottles = new TreeMap<Integer, Integer>();
    final TreeMap<Integer, Integer> crates = new TreeMap<Integer, Integer>();
    /** What a month key looks like: year, then 01 to 12. */
    private static final java.util.regex.Pattern MONTH_KEY = java.util.regex.Pattern.compile("\\d{4}-(0[1-9]|1[0-2])");
    /** Amount counted per month, "2026-09" → cents. */
    final TreeMap<String, Integer> months = new TreeMap<String, Integer>();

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
     * falls to 0 is dropped, and taking back never makes a month that was not there.
     */
    void count(boolean fromCamera, boolean crate, int cents, int qty, String month) {
        if (qty == 0) return;
        if (since == 0) since = System.currentTimeMillis();
        if (!crate) {
            if (fromCamera) scanned = Math.max(0, scanned + qty);
            else byHand = Math.max(0, byHand + qty);
        }
        bump(crate ? crates : bottles, cents, qty);
        Integer was = months.get(month);
        int now = Math.max(0, (was == null ? 0 : was) + cents * qty);
        if (now > 0) months.put(month, now);
        else if (was != null) months.remove(month);
    }

    private static void bump(TreeMap<Integer, Integer> map, int key, int qty) {
        Integer was = map.get(key);
        int now = (was == null ? 0 : was) + qty;
        if (now > 0) map.put(key, now); else map.remove(key);
    }

    static String month(long millis) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(millis);
        return String.format(java.util.Locale.ROOT, "%04d-%02d", c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1);
    }

    int bottleCount() {
        int n = 0;
        for (int q : bottles.values()) n += q;
        return n;
    }

    int crateCount() {
        int n = 0;
        for (int q : crates.values()) n += q;
        return n;
    }

    long totalCents() {
        long sum = 0;
        for (Map.Entry<Integer, Integer> e : bottles.entrySet()) sum += (long) e.getKey() * e.getValue();
        for (Map.Entry<Integer, Integer> e : crates.entrySet()) sum += (long) e.getKey() * e.getValue();
        return sum;
    }

    boolean isEmpty() {
        return bottles.isEmpty() && crates.isEmpty();
    }

    void clear() {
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
            o.put("scanned", scanned);
            o.put("hand", byHand);
            o.put("bottles", toJson(bottles));
            o.put("crates", toJson(crates));
            JSONObject m = new JSONObject();
            for (Map.Entry<String, Integer> e : months.entrySet()) m.put(e.getKey(), e.getValue());
            o.put("months", m);
            return store.write(FILE, o.toString());
        } catch (JSONException e) {
            Log.w(Store.TAG, "cannot build stats.json", e);
            return false;
        }
    }

    /** Empty when there are no numbers yet; a damaged file is recovered from its backup (Store.load). */
    static Stats load(Store store) {
        Stats s = store.load(FILE, Stats::parse);
        return s != null ? s : new Stats();
    }

    /**
     * Store.Parser for stats.json. A broken number is skipped, key or value, and the others load
     * (17.11.2026: a bad value used to cost every entry after it).
     */
    static Stats parse(String raw, Store.Skipped skipped) throws JSONException {
        Stats s = new Stats();
        JSONObject o = new JSONObject(raw);
        s.since = Math.max(0, o.optLong("since", 0));
        s.scanned = Math.max(0, o.optInt("scanned", 0));
        s.byHand = Math.max(0, o.optInt("hand", 0));
        fromJson(o.optJSONObject("bottles"), s.bottles, "bottles", skipped);
        fromJson(o.optJSONObject("crates"), s.crates, "crates", skipped);
        JSONObject m = o.optJSONObject("months");
        if (m != null) {
            for (Iterator<String> it = m.keys(); it.hasNext(); ) {
                String k = it.next();
                try {
                    // Only "2026-11": a damaged key is dead weight in the file and the backup (F-024).
                    if (!MONTH_KEY.matcher(k).matches()) throw new JSONException("month " + k);
                    int cents = m.getInt(k);
                    if (cents < 0 || m.getDouble(k) != cents) throw new JSONException("amount " + m.optString(k, ""));
                    s.months.put(k, cents);
                } catch (JSONException | RuntimeException e) {
                    skipped.entry("months " + k, e);
                }
            }
        }
        return s;
    }

    private static JSONObject toJson(TreeMap<Integer, Integer> map) throws JSONException {
        JSONObject o = new JSONObject();
        for (Map.Entry<Integer, Integer> e : map.entrySet()) o.put(String.valueOf(e.getKey()), e.getValue());
        return o;
    }

    /** Amount → count; count() keeps only counts above 0, and amounts are never negative. */
    private static void fromJson(JSONObject o, TreeMap<Integer, Integer> into, String what, Store.Skipped skipped) {
        if (o == null) return;
        for (Iterator<String> it = o.keys(); it.hasNext(); ) {
            String k = it.next();
            try {
                int cents = Integer.parseInt(k);
                int qty = o.getInt(k);
                if (cents < 0 || qty <= 0 || o.getDouble(k) != qty) throw new JSONException("count " + o.optString(k, ""));
                into.put(cents, qty);
            } catch (JSONException | RuntimeException e) {
                skipped.entry(what + " " + k, e);
            }
        }
    }
}
