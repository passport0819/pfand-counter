package app.pfandcounter;

import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Product names kept on the phone (18.11.2026): what the online lookup answered and what the user
 * typed, by barcode, with when each was last used. A barcode whose name is here is not looked up
 * again just for its name, and without internet the name still shows at once.
 *
 * Least recently used first in `entries`; past MAX the oldest online names go, typed ones last
 * (trim). Main thread only, like the list.
 */
class SavedNames {
    static final String FILE = "names.json";
    /**
     * Names kept at most (18.11.2026). A household returns a few dozen different drinks; 1000 is
     * years of them, and the file stays about 100 KB, which is rewritten whole on every change
     * (Store.write), so a change stays quick. The page lists them all and still scrolls easily.
     */
    static final int MAX = 1000;
    /** Longer is not a product name; an online name is at most 60 (ProductLookup.compose). */
    static final int MAX_NAME = 200;

    static final class Entry {
        final String code;
        final String name;
        /** Typed by the user: an online answer never replaces it. */
        final boolean typed;
        /** Last use, System.currentTimeMillis(). */
        final long used;

        Entry(String code, String name, boolean typed, long used) {
            this.code = code;
            this.name = name;
            this.typed = typed;
            this.used = used;
        }
    }

    private final Store store;
    private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<String, Entry>();
    /** Tests only: the clock. */
    long now = -1;
    /** Something here is not in the file: a use, or a name whose write failed. See saveIfNeeded(). */
    private boolean unsaved;

    SavedNames(Store store) {
        this.store = store;
        Map<String, Entry> stored = store.load(FILE, SavedNames::parse);
        if (stored != null) entries.putAll(stored);
    }

    private long now() {
        return now >= 0 ? now : System.currentTimeMillis();
    }

    /** A barcode as ProductLookup asks for it: 8 to 14 digits. Only those are kept. */
    static boolean isCode(String code) {
        return CountSession.digits(code, 8, 14);
    }

    /**
     * Store.Parser for names.json: {"<code>": {"n": name, "t": last use, "y": 1 when typed}}. A
     * broken entry costs only itself; the rest come back oldest use first, at most MAX (trim). The
     * 12- and 13-digit forms of one article are one entry (19.11.2026, F-019): the typed one wins,
     * else the newer, with the later use of the two. The app never writes both, but a hand-edited
     * or imported file may; the file changes only with the next save.
     */
    static Map<String, Entry> parse(String raw, Store.Skipped skipped) throws JSONException {
        JSONObject o = new JSONObject(raw);
        Map<String, Entry> byArticle = new LinkedHashMap<String, Entry>();
        for (Iterator<String> it = o.keys(); it.hasNext(); ) {
            String code = it.next();
            JSONObject e = o.optJSONObject(code);
            String name = e == null ? "" : e.optString("n", "").trim();
            long used = e == null ? -1 : e.optLong("t", 0);
            if (!isCode(code) || name.isEmpty() || name.length() > MAX_NAME || used < 0) {
                skipped.entry();
                continue;
            }
            Entry next = new Entry(code, name, e.optInt("y", 0) == 1, used);
            String one = longForm(code);
            Entry was = byArticle.get(one);
            if (was == null) {
                byArticle.put(one, next);
            } else {
                Entry win = next.typed != was.typed ? (next.typed ? next : was)
                        : next.used > was.used ? next : was;
                byArticle.put(one, new Entry(win.code, win.name, win.typed, Math.max(was.used, next.used)));
            }
        }
        List<Entry> all = new ArrayList<Entry>(byArticle.values());
        Collections.sort(all, new Comparator<Entry>() {
            @Override public int compare(Entry a, Entry b) {
                return Long.compare(a.used, b.used);
            }
        });
        LinkedHashMap<String, Entry> into = new LinkedHashMap<String, Entry>();
        for (Entry e : all) into.put(e.code, e);
        trim(into);
        return into;
    }

    /** One article's key: a 12-digit UPC-A as its 13-digit form with a leading 0. */
    private static String longForm(String code) {
        return code.length() == 12 ? "0" + code : code;
    }

    /**
     * Down to MAX, least recently used first, but every name the user typed outlasts every online
     * one (19.11.2026, F-019): an online name can be fetched again, a typed one cannot. Typed names
     * go only when nothing else is left. `in` is ordered oldest use first.
     */
    private static void trim(LinkedHashMap<String, Entry> in) {
        for (Iterator<Entry> it = in.values().iterator(); in.size() > MAX && it.hasNext(); ) {
            if (!it.next().typed) it.remove();
        }
        for (Iterator<Entry> it = in.values().iterator(); in.size() > MAX && it.hasNext(); ) {
            it.next();
            it.remove();
        }
    }

    private boolean save() {
        JSONObject o = new JSONObject();
        try {
            for (Entry e : entries.values()) {
                JSONObject v = new JSONObject();
                v.put("n", e.name);
                v.put("t", e.used);
                if (e.typed) v.put("y", 1);
                o.put(e.code, v);
            }
        } catch (JSONException e) {
            Log.w(Store.TAG, Store.failure("cannot build " + FILE, e));
            return false;
        }
        boolean ok = store.write(FILE, o.toString());
        unsaved = !ok;
        return ok;
    }

    /** When the app is left: the uses since the last write, and what did not reach the disk then. */
    boolean saveIfNeeded() {
        return !unsaved || save();
    }

    /** The key `code` is kept under: itself, or its 12/13-digit other form (CountSession.sameCode). */
    private String keyOf(String code) {
        if (code == null) return null;
        if (entries.containsKey(code)) return code;
        String[] others = {"0" + code, code.length() == 13 ? code.substring(1) : ""};
        for (String other : others) {
            if (CountSession.sameCode(other, code) && entries.containsKey(other)) return other;
        }
        return null;
    }

    Entry get(String code) {
        String key = keyOf(code);
        return key == null ? null : entries.get(key);
    }

    /** Applies to both the pre-check and the dialog itself, including alternate codes (C-015). */
    boolean needsLookup(String code) {
        return get(code) == null;
    }

    /** The name may have been edited since the request started (C-016). */
    String rememberAnswer(String code, String answer) {
        Entry current = get(code);
        if (current != null && current.typed) return current.name;
        if (answer != null) remember(code, answer, false);
        return answer != null ? answer : current == null ? null : current.name;
    }

    /** The saved name, or null. */
    String name(String code) {
        Entry e = get(code);
        return e == null ? null : e.name;
    }

    /**
     * Trimmed and at most MAX_NAME long; never null (F-006, 19.11.2026). Control
     * characters, direction overrides and line or paragraph separators become spaces (28.11.2026): no product name needs
     * them, and JSON writes each as six bytes, which would let MAX_LEARNED names outgrow
     * Store.MAX_BYTES (CodeRabbit on 1.3, findings 2 and 4).
     */
    static String cutName(String name) {
        String n = name == null ? "" : ProductName.oneLine(name).trim();
        return ProductName.cut(n, MAX_NAME).trim();
    }

    /**
     * Keeps `name` for `code`, as used now. An online name (typed false) never replaces one the
     * user typed; that one is only marked as used. False when nothing was kept, also when the
     * list is full of typed names and this online one would be the first to go (trim).
     */
    boolean remember(String code, String name, boolean typed) {
        if (!isCode(code) || name == null || name.trim().isEmpty()) return false;
        // As the learned entries keep it: two spellings of one name would miss each other (dropNames).
        String clean = cutName(name);
        if (clean.isEmpty()) return false;
        String key = keyOf(code);
        Entry was = key == null ? null : entries.get(key);
        if (was != null && was.typed && !typed) {
            touch(code);
            return false;
        }
        if (was != null && was.name.equals(clean) && was.typed == typed) {
            touch(code);
            return true;
        }
        if (key != null) entries.remove(key);
        String kept = key != null ? key : code;
        entries.put(kept, new Entry(kept, clean, typed, now()));
        trim(entries);
        save();
        return entries.containsKey(kept);
    }

    /**
     * Marks `code` as used now. Not written at once, a scan does not wait for that: saveIfNeeded()
     * does it for all of them. Before 25.12.2026 only the first use in twelve hours was written, so
     * a name scanned every week could still go as one not used for long (F-019).
     */
    void touch(String code) {
        String key = keyOf(code);
        if (key == null) return;
        Entry was = entries.remove(key);
        Entry fresh = new Entry(key, was.name, was.typed, now());
        entries.put(key, fresh);
        unsaved = true;
    }

    /** Deleted on purpose: the backup copy goes too, so a recovery cannot bring it back. */
    boolean remove(String code) {
        String key = keyOf(code);
        if (key == null) return false;
        Map<String, Entry> before = new LinkedHashMap<>(entries);
        entries.remove(key);
        return saveDeletion(before, false);
    }

    /** "Delete all saved names": the file is emptied and its backup dropped. */
    int clear() {
        Map<String, Entry> before = new LinkedHashMap<>(entries);
        entries.clear();
        return saveDeletion(before, true) ? before.size() : -1;
    }

    // A later touch must not silently finish a failed deletion (C-006).
    private boolean saveDeletion(Map<String, Entry> before, boolean all) {
        if (all ? store.saveAllDeleted(FILE, this::save) : store.saveDeletion(FILE, this::save)) return true;
        entries.clear();
        entries.putAll(before);
        return false;
    }

    int size() {
        return entries.size();
    }

    /**
     * Names an older version fetched with their size twice ("…, 1,5 l, 1,5 l", F-013) lose the
     * second one, "&quot;" becomes the quotation mark it stands for, and signs that turn the
     * direction of what follows go (25.12.2026), with order
     * and last use kept; typed names stay as the user wrote them.
     * Returns barcode → {old name, new name} for each one changed, so the list and the learned
     * entries can follow; saved only when something changed. Running it again finds nothing
     * (ProductName.repaired), so no marker is needed (decided 19.11.2026).
     */
    Map<String, String[]> repairNames() {
        Map<String, String[]> fixed = new LinkedHashMap<String, String[]>();
        for (Map.Entry<String, Entry> e : entries.entrySet()) {
            Entry was = e.getValue();
            if (was.typed) continue;
            String better = ProductName.repaired(was.name);
            if (better == null || better.trim().isEmpty()) continue;
            e.setValue(new Entry(was.code, better, false, was.used));
            fixed.put(was.code, new String[]{was.name, better});
        }
        if (!fixed.isEmpty()) save();
        return fixed;
    }

    /**
     * The page check's sample (19.11.2026, F-029): shown in the saved-names page so its search
     * field and "Delete all" are measured on a phone without names. In memory only, never saved;
     * dropSample() takes it out again.
     */
    boolean addSample(Entry sample) {
        if (keyOf(sample.code) != null) return false;
        entries.put(sample.code, sample);
        return true;
    }

    void dropSample(Entry sample) {
        Entry e = entries.get(sample.code);
        if (e == sample) entries.remove(sample.code);
    }

    /** Most recently used first; with `query`, only names or barcodes that contain it. */
    List<Entry> newestFirst(String query) {
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        List<Entry> out = new ArrayList<Entry>();
        for (Entry e : entries.values()) {
            if (q.isEmpty() || e.name.toLowerCase(Locale.ROOT).contains(q) || e.code.contains(q)) out.add(0, e);
        }
        return out;
    }
}
