package app.pfandcounter;

import java.util.ArrayList;
import java.util.List;

/**
 * The last count on the main screen, so "Undo last" takes back exactly that and nothing else
 * (18.11.2026): one scan, one typed barcode, one +8/+15/+25, one crate or pack. A full crate is
 * two parts (the crate and its bottles), taken back together.
 *
 * It is only offered while the list is still as that count left it: any other change (a row's
 * − or +, a new deposit, a reset, its undo) forgets it, and as a second guard the list's
 * amounts are compared with a fingerprint taken right after the count. A late product name does
 * not count as a change. Lives in memory only: an app restart forgets it on purpose.
 *
 * 19.11.2026: each part keeps the month it was counted in, so taking it back after midnight on
 * the last day of a month takes it from that month (F-024). A barcode the new-barcode question
 * just taught is remembered with what was learned for it before, so "Undo last" can forget the
 * lesson too and the next scan asks again (F-012, decided 19.11.2026).
 *
 * Kept free of Android types, so it can be tested on the computer.
 */
final class LastCount {

    /** One line's share of a count, with how the statistics counted it. */
    static final class Part {
        final String code;
        final int cents;
        final int qty;
        final boolean crate;
        final boolean fromCamera;
        /** The month the statistics booked it on (Stats.month). */
        final String month;

        Part(String code, int cents, int qty, boolean crate, boolean fromCamera, String month) {
            this.code = code;
            this.cents = cents;
            this.qty = qty;
            this.crate = crate;
            this.fromCamera = fromCamera;
            this.month = month;
        }
    }

    /** What was learned for a barcode before the count taught it: nothing (`had` false), or that rule. */
    static final class Learned {
        final String code;
        final boolean had;
        final int cents;
        final String name;
        final boolean crate;
        /** DepositRules.ORIGIN_... of that rule. */
        final int origin;

        Learned(String code, boolean had, int cents, String name, boolean crate) {
            this(code, had, cents, name, crate, 0);
        }

        Learned(String code, boolean had, int cents, String name, boolean crate, int origin) {
            this.origin = origin;
            this.code = code;
            this.had = had;
            this.cents = cents;
            this.name = name;
            this.crate = crate;
        }
    }

    private final List<Part> parts = new ArrayList<Part>();
    /** What the count is called in "Took back: …", e.g. "20 × Crate of 20". */
    private String label;
    /** The list's amounts right after the count; null while none can be taken back. */
    private String after;
    /** The statistics were cleared after the count: they no longer hold it, so only the list goes back. */
    private boolean statsGone;
    /** The label is complete as given (a full crate): a late name does not replace it. */
    private boolean fixedLabel;
    /** Set when the count came with a new lesson (F-012); null otherwise. */
    private Learned learned;

    /** A new count begins; the one before can no longer be taken back. */
    void start() {
        forget();
    }

    /** Part of the count that is being made; `qty` above 0. */
    void part(String code, int cents, int qty, boolean crate, boolean fromCamera) {
        part(code, cents, qty, crate, fromCamera, Stats.month(System.currentTimeMillis()));
    }

    /** As above, booked on `month` (the tests set it; the app counts now). */
    void part(String code, int cents, int qty, boolean crate, boolean fromCamera, String month) {
        if (qty <= 0) return;
        after = null;
        parts.add(new Part(code, cents, qty, crate, fromCamera, month));
    }

    /** The count is complete: from this list on, and only from it, it can be taken back. */
    void done(CountSession list, String label) {
        done(list, label, false);
    }

    /** As above; `fixed` keeps `label` as it is (a full crate names itself, F-011). */
    void done(CountSession list, String label, boolean fixed) {
        this.label = label;
        fixedLabel = fixed;
        after = parts.isEmpty() ? null : fingerprint(list);
    }

    /**
     * The count just done taught `code` (F-012): what was learned for it before, so taking the
     * count back can restore that. Only while the count can still be taken back.
     */
    void learned(Learned before) {
        if (after != null) learned = before;
    }

    /** The lesson that goes with the count, or null. Read before takeBack(), which forgets it. */
    Learned learned() {
        return after != null ? learned : null;
    }

    /** The learned barcodes were changed by hand meanwhile: undo leaves them as they are now. */
    void rulesChanged() {
        learned = null;
    }

    void forget() {
        parts.clear();
        label = null;
        after = null;
        statsGone = false;
        fixedLabel = false;
        learned = null;
    }

    /** "Clear statistics" after the count (18.11.2026): taking it back then leaves them empty. */
    void statsCleared() {
        statsGone = true;
    }

    /** True while `list` is exactly as the last count left it. */
    boolean available(CountSession list) {
        return after != null && after.equals(fingerprint(list));
    }

    String label() {
        return label;
    }

    /**
     * The label with the line's name as it is now: a product name that arrived after the count
     * replaces the "Unknown product" it was counted under (18.11.2026).
     */
    String label(CountSession list) {
        if (parts.isEmpty() || list == null || fixedLabel) return label;
        Part p = parts.get(parts.size() - 1);
        CountSession.Line line = find(list, p);
        if (line == null || line.name == null || line.name.trim().isEmpty()) return label;
        return p.qty > 1 ? p.qty + " × " + line.name : line.name;
    }

    /**
     * Takes the count back from the list (quantity down, the line gone at 0) and from the
     * statistics, as they counted it. False, with nothing changed, when it is no longer the last
     * thing that happened to the list. Either way it can be taken back only once.
     */
    boolean takeBack(CountSession list, Stats stats) {
        if (!available(list)) {
            forget();
            return false;
        }
        List<CountSession.Line> lines = new ArrayList<CountSession.Line>();
        int[] need = new int[parts.size()];
        for (int i = 0; i < parts.size(); i++) {
            Part p = parts.get(i);
            CountSession.Line line = find(list, p);
            if (line == null) {
                forget();
                return false;
            }
            lines.add(line);
            for (int j = 0; j <= i; j++) if (lines.get(j) == line) need[j] += p.qty;
        }
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).qty < need[i]) {
                forget();
                return false;
            }
        }
        for (int i = 0; i < parts.size(); i++) {
            Part p = parts.get(i);
            CountSession.Line line = lines.get(i);
            line.take(p.qty); // the newest pieces of the row are this count
            if (line.qty <= 0) list.remove(line);
            if (stats != null && !statsGone) stats.count(p.fromCamera, p.crate, p.cents, -p.qty, p.month);
        }
        forget();
        return true;
    }

    /** The line CountSession.add() put the part on: same article, amount and kind. */
    private static CountSession.Line find(CountSession list, Part p) {
        for (CountSession.Line l : list.lines()) {
            if (CountSession.sameCode(l.code, p.code) && l.cents == p.cents && l.crate == p.crate) return l;
        }
        return null;
    }

    /** The list's lines, amounts and quantities in order; names are left out (a late name changes nothing). */
    static String fingerprint(CountSession list) {
        StringBuilder b = new StringBuilder();
        for (CountSession.Line l : list.lines()) {
            b.append(l.code).append('|').append(l.cents).append('|').append(l.crate ? 'k' : 'b')
                    .append('|').append(l.qty).append('\n');
        }
        return b.toString();
    }
}
