package app.pfandcounter;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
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
        // A clock correction must never move later resets into the future (C-026).
        final long id;
        final long time;
        final LocalDate day;
        final long cents;
        final long items;
        final long crates;

        Entry(long id, long time, LocalDate day, long cents, long items, long crates) {
            this.id = id;
            this.time = time;
            this.day = day;
            this.cents = cents;
            this.items = items;
            this.crates = crates;
        }

        // Old files have no local day. Keep converting those at display time (C-026).
        LocalDate date(ZoneId zone) {
            return day != null ? day : localDay(time, zone);
        }

        JSONObject toJson() throws JSONException {
            JSONObject x = new JSONObject();
            x.put("id", id);
            x.put("t", time);
            if (day != null) x.put("day", day.toString());
            x.put("c", cents);
            x.put("i", items);
            x.put("k", crates);
            return x;
        }

        static Entry fromJson(JSONObject x) throws JSONException {
            long time = x.getLong("t"), id = x.optLong("id", time);
            long cents = x.getLong("c"), items = x.getLong("i"), crates = x.getLong("k");
            // Leave room for all MAX rows even when the file is damaged (C-027).
            long limit = Long.MAX_VALUE / MAX;
            if (time <= 0 || id <= 0 || id > limit || cents < 0 || items < 0 || crates < 0
                    || cents > limit || items > limit || crates > limit) throw new JSONException("entry");
            String day = x.optString("day", "");
            return new Entry(id, time, day.isEmpty() ? null : LocalDate.parse(day), cents, items, crates);
        }
    }

    /** Oldest first. */
    final ArrayList<Entry> entries = new ArrayList<Entry>();
    /**
     * The entry the last reset made, 0 when it made none (switch off). "Undo reset" takes exactly
     * this one back, not a look-alike from earlier. Kept in the file, so it survives a restart.
     */
    long pending;

    // Only the most recent reset can be undone. Its displaced row is outside the visible history (C-025).
    private Entry displaced;

    Entry add(long now, long cents, long items, long crates) {
        return add(now, cents, items, crates, ZoneId.systemDefault());
    }

    Entry add(long now, long cents, long items, long crates, ZoneId zone) {
        long last = entries.isEmpty() ? 0 : entries.get(entries.size() - 1).id;
        Entry e = new Entry(last + 1, now, localDay(now, zone),
                Math.max(0, cents), Math.max(0, items), Math.max(0, crates));
        entries.add(e);
        displaced = entries.size() > MAX ? entries.remove(0) : null;
        pending = e.id;
        return e;
    }

    /** A reset made no entry or a new count ended the chance to undo it. */
    void noEntry() {
        pending = 0;
        displaced = null;
    }

    /** To try a change on, so a failed save leaves this one as the disk has it. */
    History copy() {
        History h = new History();
        h.entries.addAll(entries);
        h.pending = pending;
        h.displaced = displaced;
        return h;
    }

    void finishReset(Store store) {
        boolean open = pending != 0;
        noEntry();
        // On the disk too: the extra row goes when undo expires (C-025), and a later reset whose
        // history cannot be saved must not find this entry's number again.
        if (open) save(store);
    }

    /** "Undo reset": the entry the last reset made goes. True when there was one. */
    boolean undoReset() {
        long id = pending;
        Entry restore = displaced;
        noEntry();
        if (id == 0) return false;
        for (int i = entries.size() - 1; i >= 0; i--) {
            if (entries.get(i).id == id) {
                entries.remove(i);
                if (restore != null) entries.add(0, restore);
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
        noEntry();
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

    private static LocalDate localDay(long millis, ZoneId zone) {
        return Instant.ofEpochMilli(millis).atZone(zone).toLocalDate();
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
            sb.append(csvField(e.date(zone).toString())).append(',')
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
            for (Entry e : entries) a.put(e.toJson());
            if (displaced != null) o.put("displaced", displaced.toJson());
            o.put("entries", a);
            o.put("pending", pending);
            return store.write(FILE, o.toString());
        } catch (JSONException e) {
            Log.w(Store.TAG, Store.failure("cannot build history.json", e));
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
                    h.entries.add(Entry.fromJson(a.getJSONObject(i)));
                } catch (JSONException | RuntimeException e) {
                    skipped.entry();
                }
            }
        }
        // Legacy IDs are timestamps. New IDs preserve insertion order even after a clock change.
        h.entries.sort((x, y) -> Long.compare(x.id, y.id));
        while (h.entries.size() > MAX) h.entries.remove(0);
        h.pending = Math.max(0, o.optLong("pending", 0));
        JSONObject old = o.optJSONObject("displaced");
        if (old != null && h.entries.size() == MAX && h.entries.get(MAX - 1).id == h.pending) {
            try {
                Entry e = Entry.fromJson(old);
                if (e.id < h.entries.get(0).id) h.displaced = e;
            } catch (JSONException | RuntimeException e) {
                skipped.entry();
            }
        }
        return h;
    }
}
