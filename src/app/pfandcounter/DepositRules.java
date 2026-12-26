package app.pfandcounter;

import android.content.res.Resources;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * What a barcode is worth.
 *
 * A barcode does not carry the deposit — German deposit law marks single-use containers with a
 * separate DPG security label, not with anything inside the EAN. So the app keeps a list:
 * a small seeded part it ships with, and everything the user teaches it.
 */
class DepositRules {
    static final int NONE = 0;
    static final int REUSABLE_SMALL = 8;   // beer-style reusable bottle up to 0.5 l
    static final int REUSABLE = 15;        // most other reusable bottles
    static final int SINGLE_USE = 25;      // single-use PET bottle or can
    /** The usual crate deposit, "in der Regel 1,50 €" (Wikipedia „Getränkekiste“, read 28.09.2026). */
    static final int CRATE = 150;
    /** One half of a crate that splits in two: half the deposit (same source). */
    static final int HALF_CRATE = 75;
    /** What the user taught, by barcode. */
    static final String FILE = "rules.json";
    /**
     * Learned barcodes kept at most (19.11.2026, F-006). Each one is a tap of the user's; a
     * household learns a few hundred. A file with even more is damage or not the app's own, and a
     * backup file brought in from outside (LearnedBackup) must not flood the list.
     */
    static final int MAX_LEARNED = 10_000;

    /**
     * Where a learned amount came from (rules.json "o"), for the contribution list: a tap of the
     * user's, the optional extra source of a local build, or unknown (saved by an older version,
     * or from a file without it).
     */
    static final int ORIGIN_UNKNOWN = 0, ORIGIN_TAPPED = 1, ORIGIN_SOURCE = 2;

    static int originOf(String mark) {
        return "t".equals(mark) ? ORIGIN_TAPPED : "s".equals(mark) ? ORIGIN_SOURCE : ORIGIN_UNKNOWN;
    }

    static String originMark(int origin) {
        return origin == ORIGIN_TAPPED ? "t" : origin == ORIGIN_SOURCE ? "s" : null;
    }

    static class Rule {
        final int cents;
        final String name;
        final boolean learned;
        /** A barcode the user taught as a crate's own label, counted apart from bottles. */
        final boolean crate;
        /** ORIGIN_..., for learned entries. */
        final int origin;

        Rule(int cents, String name, boolean learned) {
            this(cents, name, learned, false);
        }

        Rule(int cents, String name, boolean learned, boolean crate) {
            this(cents, name, learned, crate, ORIGIN_UNKNOWN);
        }

        Rule(int cents, String name, boolean learned, boolean crate, int origin) {
            this.origin = origin;
            this.cents = cents;
            this.name = name;
            this.learned = learned;
            this.crate = crate;
        }
    }

    private final Store store;
    private final Resources resources;
    private final Map<String, Rule> learned = new LinkedHashMap<String, Rule>();
    private Map<String, Rule> shipped;
    /** Told when learn() turns a new barcode away because MAX_LEARNED are learned already. */
    private Runnable onFull;
    // Barcodes the list marks "?": its sources contradict each other, so the user decides —
    // no extra source may answer for them either (see ExtraSource).
    private final Set<String> askAlways = Collections.synchronizedSet(new HashSet<String>());

    DepositRules(Store store, Resources resources) {
        this.store = store;
        this.resources = resources;
        load();
        // Reading the shipped list costs a few tens of milliseconds; do it off the main thread
        // so the camera comes up first. A scan arriving earlier simply loads it on the spot.
        new Thread(new Runnable() {
            @Override public void run() {
                shippedList();
            }
        }, "deposit-list").start();
    }

    /**
     * The list the app ships with: drink cans (single-use, 0.25 by law) and German glass beer
     * bottles (0.08 by the pooled-bottle custom). Built by tools/seed-build.py from Open Food
     * Facts; the list's header names its sources.
     */
    private synchronized Map<String, Rule> shippedList() {
        if (shipped != null) return shipped;
        Map<String, Rule> list = new HashMap<String, Rule>();
        InputStream in = null;
        try {
            in = resources.openRawResource(R.raw.deposits);
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(in, StandardCharsets.UTF_8), 32768);
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty() || line.charAt(0) == '#') continue;
                int first = line.indexOf('\t');
                if (first < 0) continue;
                int second = line.indexOf('\t', first + 1);
                String code = line.substring(0, first);
                String cents = second < 0 ? line.substring(first + 1) : line.substring(first + 1, second);
                String name = second < 0 ? "" : line.substring(second + 1);
                if (cents.trim().equals("?")) {
                    askAlways.add(code);
                    continue;
                }
                try {
                    list.put(code, new Rule(Integer.parseInt(cents.trim()), name, false));
                } catch (NumberFormatException ignored) {
                    // a damaged line must not cost the whole list
                }
            }
        } catch (Exception e) {
            Log.w(Store.TAG, Store.failure("shipped deposit list unreadable", e));
        } finally {
            if (in != null) try { in.close(); } catch (Exception ignored) { }
        }
        Log.i(Store.TAG, "shipped deposit list: " + list.size() + " barcodes");
        shipped = list;
        return shipped;
    }

    /** What the user taught; a damaged file is recovered from its backup (Store.load). */
    private void load() {
        Map<String, Rule> stored = store.load(FILE, DepositRules::parse);
        if (stored != null) learned.putAll(stored);
    }

    /**
     * Store.Parser for rules.json. One broken entry is skipped, the others load: before, it cost
     * every entry after it, and the next save wrote the file without them (17.11.2026). Since
     * 19.11.2026 (F-006) a key must be a barcode (SavedNames.isCode), a name is trimmed and cut to
     * SavedNames.MAX_NAME, and past MAX_LEARNED entries the rest is skipped.
     */
    static Map<String, Rule> parse(String raw, Store.Skipped skipped) throws JSONException {
        Map<String, Rule> into = new LinkedHashMap<String, Rule>();
        JSONObject o = new JSONObject(raw);
        for (Iterator<String> it = o.keys(); it.hasNext(); ) {
            String code = it.next();
            if (!SavedNames.isCode(code)) {
                skipped.entry();
                continue;
            }
            if (into.size() >= MAX_LEARNED) {
                skipped.entry();
                continue;
            }
            try {
                JSONObject e = o.getJSONObject(code);
                int cents = e.getInt("c");
                if (cents < 0 || cents > CountSession.MAX_CENTS || e.getDouble("c") != cents) {
                    skipped.entry();
                    continue;
                }
                // The same article saved under both forms (before keys were matched): the later
                // entry wins, under its own key. The file changes only with the next save.
                String other = otherForm(code);
                if (other != null) into.remove(other);
                into.put(code, new Rule(cents, SavedNames.cutName(e.optString("n", "")), true,
                        "crate".equals(e.optString("k", "")), originOf(e.optString("o", ""))));
            } catch (JSONException | RuntimeException e) {
                skipped.entry();
            }
        }
        return into;
    }

    private boolean save() {
        JSONObject o = new JSONObject();
        try {
            for (Map.Entry<String, Rule> e : learned.entrySet()) {
                JSONObject v = new JSONObject();
                v.put("c", e.getValue().cents);
                v.put("n", e.getValue().name == null ? "" : e.getValue().name);
                if (e.getValue().crate) v.put("k", "crate");
                if (originMark(e.getValue().origin) != null) v.put("o", originMark(e.getValue().origin));
                o.put(e.getKey(), v);
            }
        } catch (JSONException e) {
            Log.w(Store.TAG, Store.failure("cannot build rules.json", e));
            return false;
        }
        boolean ok = store.write(FILE, o.toString());
        unsaved = !ok;
        return ok;
    }

    /** Something taught did not reach the disk (storage full). */
    private boolean unsaved;

    /**
     * When the app is left: a lesson whose write failed is tried again, as the list is. A failed
     * deletion or import was taken back at once, so this never completes one in silence.
     */
    synchronized boolean saveIfNeeded() {
        return !unsaved || save();
    }

    /**
     * The same article written the other way, or null: a 12-digit UPC-A and the 13-digit GS1
     * form with a leading 0 (as a GS1 QR code carries it) name one product.
     */
    static String otherForm(String code) {
        if (code == null) return null;
        if (code.length() == 12) return "0" + code;
        if (code.length() == 13 && code.charAt(0) == '0') return code.substring(1);
        return null;
    }

    /** The key `code` is learned under (itself or its other form), or null. */
    private String learnedKey(String code) {
        if (learned.containsKey(code)) return code;
        String other = otherForm(code);
        return other != null && learned.containsKey(other) ? other : null;
    }

    /** Null means: we do not know this barcode and have to ask. */
    synchronized Rule lookup(String code) {
        String key = learnedKey(code);        // what the user taught always wins
        if (key != null) return learned.get(key);
        // Every other bottle is looked up the same way, in one list: one place to look and
        // nothing to keep in step.
        return shippedRule(shippedList(), code);
    }

    /** What the shipped list says for this barcode, learned amounts aside, or null. */
    Rule shipped(String code) {
        return shippedRule(shippedList(), code);
    }

    // After an override is forgotten, either form may reveal the original amount (C-032).
    static Rule shippedRule(Map<String, Rule> list, String code) {
        Rule r = list.get(code);
        String other = otherForm(code);
        if (r == null && other != null) r = list.get(other);
        return r;
    }

    /** True when the shipped list says this barcode must always be asked about. */
    boolean mustAsk(String code) {
        shippedList();
        String other = otherForm(code);
        return askAlways.contains(code) || (other != null && askAlways.contains(other));
    }

    private Map<String, int[]> makerIndex;
    private boolean makerIndexComing;

    /**
     * Builds the index makerHint() needs off the main thread, while an unknown barcode is looked up;
     * the window that asks about it used to wait for this the first time.
     */
    void prepareMakerHint() {
        synchronized (this) {
            if (makerIndex != null || makerIndexComing) return;
            makerIndexComing = true;
        }
        new Thread(() -> {
            Map<String, int[]> index = makerIndexOf(shippedList());
            synchronized (DepositRules.this) {
                if (makerIndex == null) makerIndex = index;
            }
        }, "maker-index").start();
    }

    private static Map<String, int[]> makerIndexOf(Map<String, Rule> list) {
        Map<String, Integer> cents = new HashMap<String, Integer>();
        for (Map.Entry<String, Rule> e : list.entrySet()) cents.put(e.getKey(), e.getValue().cents);
        return MakerHint.index(cents);
    }

    /**
     * What other barcodes of the same maker in the shipped list suggest for an unknown one
     * (MakerHint): {cents, siblings}, or null. Learned amounts do not count — they are one
     * person's taps, not the measured list.
     */
    synchronized int[] makerHint(String code, ProductLookup.Info info) {
        if (info == null || info.source != ProductLookup.Source.FOOD) return null;
        if (makerIndex == null) makerIndex = makerIndexOf(shippedList());
        return MakerHint.hint(code, makerIndex, info.productName, info.quantity, info.categories,
                info.packaging, info.labels);
    }

    int shippedCount() {
        return shippedList().size();
    }

    synchronized int learnedCount() {
        return learned.size();
    }

    /**
     * Kept under the key the article is already learned under, so it never shows twice. The name is
     * cut as parse() would cut it. A new barcode past MAX_LEARNED is not learned, since parse()
     * would drop it at the next start (CodeRabbit on 1.3, finding 1): false then, and onFull hears
     * of it; the caller still counts the scan as chosen. A learned barcode may always change.
     */
    boolean learn(String code, int cents, String name) {
        return learn(code, cents, name, false);
    }

    /** As below, keeping where the amount learned so far came from: for a new name only. */
    synchronized boolean learn(String code, int cents, String name, boolean crate) {
        String key = learnedKey(code);
        return learn(code, cents, name, crate, key == null ? ORIGIN_UNKNOWN : learned.get(key).origin);
    }

    synchronized boolean learn(String code, int cents, String name, boolean crate, int origin) {
        String key = learnedKey(code);
        if (key == null && learned.size() >= MAX_LEARNED) {
            Log.w(Store.TAG, "learned list full (" + MAX_LEARNED + "), not learning a new barcode");
            if (onFull != null) onFull.run();
            return false;
        }
        if (key != null) learned.remove(key);   // to the end: the order is that of the last lesson
        learned.put(key != null ? key : code, new Rule(cents, SavedNames.cutName(name), true, crate, origin));
        save();
        return true;
    }

    /** Called on the learning thread whenever learn() turns a new barcode away. */
    void setOnFull(Runnable r) {
        onFull = r;
    }

    /** Only drops what the user taught; a seeded rule stays. */
    synchronized boolean forget(String code) {
        Map<String, Rule> before = learnedList();
        boolean had = learned.remove(code) != null;
        String other = otherForm(code);
        if (other != null && learned.remove(other) != null) had = true;
        return had && saveDeletion(before, false);
    }

    /**
     * Saved product names deleted on purpose (19.11.2026, F-007): every learned entry whose name is
     * the deleted one (code → name, either barcode form) gets `blank` instead; deposit and crate
     * stay, a different name given there stays. One write for all of them, and the backup copy
     * goes, so rules.json.bak cannot bring a deleted name back. Before, "Delete all saved names"
     * rewrote the file once per name. Returns how many entries changed.
     */
    synchronized int dropNames(Map<String, String> namesByCode, String blank) {
        Map<String, Rule> before = learnedList();
        int changed = 0;
        for (Map.Entry<String, String> e : namesByCode.entrySet()) {
            String key = learnedKey(e.getKey());
            Rule r = key == null ? null : learned.get(key);
            if (r == null || r.name == null || e.getValue() == null) continue;
            if (!SavedNames.cutName(r.name).equals(SavedNames.cutName(e.getValue()))) continue;
            learned.put(key, new Rule(r.cents, blank, true, r.crate, r.origin));
            changed++;
        }
        return changed > 0 && !saveDeletion(before, false) ? -1 : changed;
    }

    /**
     * Entries from a backup file (LearnedBackup), all in one write: each goes under the key the
     * article is already learned under, so it never shows twice. The caller has decided what may
     * replace a learned amount; nothing else is checked here.
     * Only entries that fit and reached disk may affect the list (C-008).
     */
    synchronized Map<String, Rule> putAll(Map<String, Rule> entries) {
        Map<String, Rule> before = learnedList();
        Map<String, Rule> accepted = accept(learned, entries);
        if (!accepted.isEmpty() && !save()) {
            learned.clear();
            learned.putAll(before);
            return null;
        }
        return accepted;
    }

    static Map<String, Rule> accept(Map<String, Rule> target, Map<String, Rule> entries) {
        Map<String, Rule> accepted = new LinkedHashMap<>();
        for (Map.Entry<String, Rule> e : entries.entrySet()) {
            Rule r = e.getValue();
            String key = e.getKey();
            if (r == null || !SavedNames.isCode(key)) continue;
            String other = otherForm(key);
            if (!target.containsKey(key) && other != null && target.containsKey(other)) key = other;
            if (!target.containsKey(key) && target.size() >= MAX_LEARNED) continue;
            Rule rule = new Rule(r.cents, SavedNames.cutName(r.name), true, r.crate, r.origin);
            target.put(key, rule);
            accepted.put(key, rule);
        }
        return accepted;
    }

    synchronized boolean isLearned(String code) {
        return learnedKey(code) != null;
    }

    /** What the user taught, newest last; a copy, so the caller may show it at leisure. */
    synchronized Map<String, Rule> learnedList() {
        return new LinkedHashMap<String, Rule>(learned);
    }

    /** "Forget all learned": the shipped list stays. */
    synchronized boolean forgetAll() {
        Map<String, Rule> before = learnedList();
        learned.clear();
        return saveDeletion(before, true);
    }

    // Keep the in-memory rules in sync with the surviving file (C-006).
    private boolean saveDeletion(Map<String, Rule> before, boolean all) {
        if (all ? store.saveAllDeleted(FILE, this::save) : store.saveDeletion(FILE, this::save)) return true;
        learned.clear();
        learned.putAll(before);
        return false;
    }

    /**
     * The one known barcode (learned or shipped) that differs from `code` in exactly two digits,
     * or null when there is none or more than one. A misread the check digit lets through always
     * changes at least two digits, so this is the likeliest "meant" code. Siblings of the same
     * maker differ the same way, hence only a suggestion. Measured 29.09.2026 on the shipped
     * list, each code against the others: 2 115 of 9 868 have exactly one such neighbour.
     */
    synchronized String similar(String code) {
        if (code == null) return null;
        String found = null;
        for (Map<String, Rule> list : new Map[]{learned, shippedList()}) {
            for (String other : list.keySet()) {
                if (other.length() != code.length() || other.equals(code) || other.equals(found)) continue;
                int diff = 0;
                for (int i = 0; i < code.length() && diff <= 2; i++) {
                    if (code.charAt(i) != other.charAt(i)) diff++;
                }
                if (diff != 2) continue;
                if (found != null) return null;
                found = other;
            }
        }
        return found;
    }
}
