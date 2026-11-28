package app.pfandcounter;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * The optional return history (FEAT-006, 26.11.2026): one entry for every list the user resets,
 * with the time, the total, the item count and the crate count. No barcodes, no names, no places.
 * Kept only while the switch "Keep a history" is on (default off, so nothing is stored unasked);
 * the newest {@value #MAX} entries stay. Android-free apart from Log, so a laptop probe runs it.
 */
class History {
    static final String FILE = "history.json";
    static final int MAX = 500;
    /** What a CSV file starts with; fixed English, so a spreadsheet template keeps working. */
    static final String CSV_HEADER = "date,total_eur,items,crates";

    static final class Entry {
        /** When the list was reset, in milliseconds; unique, so it also names the entry. */
        final long time;
        final int cents;
        final int items;
        final int crates;

        Entry(long time, int cents, int items, int crates) {
            this.time = time;
            this.cents = cents;
            this.items = items;
            this.crates = crates;
        }
    }

    /** Oldest first. */
    final ArrayList<Entry> entries = new ArrayList<Entry>();
    /**
     * The entry the last reset made, 0 when it made none (switch off). "Undo reset" takes exactly
     * this one back, not a look-alike from earlier. Kept in the file, so it survives a restart.
     */
    long pending;

    /** Adds the entry for a reset; the oldest go once there are more than MAX. Returns it. */
    Entry add(long now, int cents, int items, int crates) {
        long last = entries.isEmpty() ? 0 : entries.get(entries.size() - 1).time;
        Entry e = new Entry(Math.max(now, last + 1), Math.max(0, cents), Math.max(0, items), Math.max(0, crates));
        entries.add(e);
        while (entries.size() > MAX) entries.remove(0);
        pending = e.time;
        return e;
    }

    /** A reset that made no entry (switch off): an "Undo reset" then has nothing to take back. */
    void noEntry() {
        pending = 0;
    }

    /** "Undo reset": the entry the last reset made goes. True when there was one. */
    boolean undoReset() {
        long id = pending;
        pending = 0;
        if (id == 0) return false;
        for (int i = entries.size() - 1; i >= 0; i--) {
            if (entries.get(i).time == id) {
                entries.remove(i);
                return true;
            }
        }
        return false;
    }

    boolean isEmpty() {
        return entries.isEmpty();
    }

    void clear() {
        entries.clear();
        pending = 0;
    }

    long totalCents() {
        long sum = 0;
        for (Entry e : entries) sum += e.cents;
        return sum;
    }

    /** Newest first, as the page shows them. */
    List<Entry> newestFirst() {
        List<Entry> out = new ArrayList<Entry>(entries);
        Collections.reverse(out);
        return out;
    }

    // --- export ----------------------------------------------------------------

    static String day(long millis, ZoneId zone) {
        return Instant.ofEpochMilli(millis).atZone(zone).toLocalDate().toString();
    }

    static String euros(long cents) {
        return String.format(Locale.ROOT, "%d.%02d", cents / 100, cents % 100);
    }

    /** One CSV field (RFC 4180): quoted when it holds a comma, a quote or a line break. */
    static String csvField(String s) {
        if (s == null) return "";
        if (s.indexOf(',') < 0 && s.indexOf('"') < 0 && s.indexOf('\n') < 0 && s.indexOf('\r') < 0) return s;
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }

    /** The whole history as a CSV file, oldest first, lines ended by CRLF. */
    String toCsv(ZoneId zone) {
        StringBuilder sb = new StringBuilder(CSV_HEADER).append("\r\n");
        for (Entry e : entries) {
            sb.append(csvField(day(e.time, zone))).append(',')
                    .append(euros(e.cents)).append(',')
                    .append(e.items).append(',')
                    .append(e.crates).append("\r\n");
        }
        return sb.toString();
    }

    // --- file ------------------------------------------------------------------

    /** False when the history did not reach the disk. */
    boolean save(Store store) {
        try {
            JSONObject o = new JSONObject();
            JSONArray a = new JSONArray();
            for (Entry e : entries) {
                JSONObject x = new JSONObject();
                x.put("t", e.time);
                x.put("c", e.cents);
                x.put("i", e.items);
                x.put("k", e.crates);
                a.put(x);
            }
            o.put("entries", a);
            o.put("pending", pending);
            return store.write(FILE, o.toString());
        } catch (JSONException e) {
            Log.w(Store.TAG, "cannot build history.json", e);
            return false;
        }
    }

    /** Empty when there is no file yet; a damaged one is recovered from its backup (Store.load). */
    static History load(Store store) {
        History h = store.load(FILE, History::parse);
        return h != null ? h : new History();
    }

    /** Store.Parser for history.json: a broken entry is skipped, the others load. */
    static History parse(String raw, Store.Skipped skipped) throws JSONException {
        History h = new History();
        JSONObject o = new JSONObject(raw);
        JSONArray a = o.optJSONArray("entries");
        if (a != null) {
            for (int i = 0; i < a.length(); i++) {
                try {
                    JSONObject x = a.getJSONObject(i);
                    long t = x.getLong("t");
                    int c = x.getInt("c"), n = x.getInt("i"), k = x.getInt("k");
                    if (t <= 0 || c < 0 || n < 0 || k < 0) throw new JSONException("entry " + i);
                    h.entries.add(new Entry(t, c, n, k));
                } catch (JSONException | RuntimeException e) {
                    skipped.entry("history " + i, e);
                }
            }
        }
        Collections.sort(h.entries, new Comparator<Entry>() {
            @Override public int compare(Entry x, Entry y) {
                return Long.compare(x.time, y.time);
            }
        });
        while (h.entries.size() > MAX) h.entries.remove(0);
        h.pending = Math.max(0, o.optLong("pending", 0));
        return h;
    }
}
