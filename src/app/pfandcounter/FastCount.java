package app.pfandcounter;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * The small rules behind the "faster counting" additions (v1.3, 25.11.2026), kept apart from the
 * screens so they can be tested on the laptop: the quantity of a long press on +0,08€ / +0,15€ /
 * +0,25€, the tone tier of a count, and the crate favourites (pinned and last used).
 */
final class FastCount {
    private FastCount() { }

    // --- quick quantity (FEAT-009) ------------------------------------------

    /** The ready-made choices of the quick picker, besides a typed number. */
    static final int[] QUICK = {2, 4, 6, 10};
    static final int MAX_QUANTITY = 99;

    /** A typed quantity: a whole number from 1 to 99; anything else is -1. */
    static int quantity(String typed) {
        String t = typed == null ? "" : typed.trim();
        if (!t.matches("\\p{Nd}{1,2}")) return -1; // Arabic and Persian digits as well; parseInt reads them
        int n = Integer.parseInt(t);
        return n >= 1 && n <= MAX_QUANTITY ? n : -1;
    }

    // --- tone tiers (FEAT-005) ----------------------------------------------

    static final int TIER_OTHER = 0, TIER_8 = 1, TIER_15 = 2, TIER_25 = 3;

    /** Which tone a count gets: one per bottle deposit, a neutral one for crates and other amounts. */
    static int toneTier(int cents, boolean crate) {
        if (crate) return TIER_OTHER;
        // The three bottle deposits themselves (DepositRules.REUSABLE_SMALL, REUSABLE, SINGLE_USE),
        // spelled out so this file stands alone for the laptop probe.
        if (cents == 8) return TIER_8;
        if (cents == 15) return TIER_15;
        if (cents == 25) return TIER_25;
        return TIER_OTHER;
    }

    // --- crate favourites (FEAT-010) ----------------------------------------

    /** How many crates can be pinned. */
    static final int MAX_PINS = 2;
    /** Own file; an old installation has none, and then nothing is pinned. */
    static final String FAVOURITES_FILE = "crate-favourites.json";

    /** Pinned crates (oldest first) and the crate counted last; keys of CrateSheet.Pack. */
    static final class Favourites {
        final List<String> pins = new ArrayList<String>();
        String last;

        boolean pinned(String key) {
            return pins.contains(key);
        }

        /** Pins a crate, or unpins it when it was pinned; a third pin pushes out the oldest. */
        void togglePin(String key) {
            if (!pins.remove(key)) {
                pins.add(key);
                while (pins.size() > MAX_PINS) pins.remove(0);
            }
        }

        void used(String key) {
            last = key;
        }

        /** A deleted own crate: its pin must not keep one of the few places (review 26.11., F-003). */
        void forget(String key) {
            pins.remove(key);
            if (key.equals(last)) last = null;
        }

        /**
         * `keys` (all crates, in their usual order) with the favourites first: the pinned ones in
         * pin order, then the one used last unless it is pinned. Keys that no longer exist (a
         * deleted own pack) are dropped from the head. `head[0]` is how many lead the list.
         */
        List<String> order(List<String> keys, int[] head) {
            List<String> out = new ArrayList<String>();
            for (String p : pins) if (keys.contains(p) && !out.contains(p)) out.add(p);
            if (last != null && keys.contains(last) && !out.contains(last)) out.add(last);
            if (head != null && head.length > 0) head[0] = out.size();
            for (String k : keys) if (!out.contains(k)) out.add(k);
            return out;
        }

        String toJson() {
            try {
                JSONObject o = new JSONObject();
                JSONArray arr = new JSONArray();
                for (String p : pins) arr.put(p);
                o.put("pins", arr);
                if (last != null) o.put("last", last);
                return o.toString();
            } catch (JSONException e) {
                return "{}";
            }
        }

        /** Store.Parser: anything unreadable inside is skipped, never the whole file. */
        static Favourites parse(String raw, Store.Skipped skipped) throws JSONException {
            Favourites f = new Favourites();
            JSONObject o = new JSONObject(raw);
            JSONArray arr = o.optJSONArray("pins");
            for (int i = 0; arr != null && i < arr.length(); i++) {
                String k = arr.optString(i, "");
                if (k.isEmpty() || f.pins.contains(k)) {
                    skipped.entry();
                    continue;
                }
                f.pins.add(k);
            }
            while (f.pins.size() > MAX_PINS) f.pins.remove(0);
            String last = o.optString("last", "");
            if (!last.isEmpty()) f.last = last;
            return f;
        }
    }
}
