package app.pfandcounter;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The learned barcodes as a file the user keeps where they like, and back (19.11.2026, G347): for
 * a new phone, or before "Forget all". Only what DepositRules stores for each barcode goes in
 * (code, deposit, name, crate, and where the amount came from); nothing else of the app, no keys, no settings.
 *
 *   {"format":"pfand-counter-learned","version":1,"exported":"2026-11-19",
 *    "codes":[{"code":"4001234567890","cents":25,"name":"…","crate":false,"origin":"t"}]}
 *
 * "origin" is optional (DepositRules.originMark); older versions skip it, a file without it or with
 * another value counts as unknown.
 *
 * A file from outside is not trusted (F-006): at most MAX_BYTES are read, a file that is not this
 * format or not this version is refused as a whole, every entry must be a valid barcode with an
 * amount the app can count, names are trimmed and cut like the app's own. Loading never replaces a
 * learned amount on its own: compare() sorts the file into new, same and different, and the user
 * picks what goes in (toApply).
 *
 * Free of Android types (org.json aside), so a laptop test can run it.
 */
final class LearnedBackup {
    static final String FORMAT = "pfand-counter-learned";
    static final int VERSION = 1;
    /**
     * Read at most this much of a file (F-006). An entry with a name of the usual length (online
     * names are at most 60) takes about 110 bytes; a household's few hundred take a few dozen KB.
     * The app's own file must always load again, also with MAX_LEARNED entries and the longest names
     * (200 characters of 3 bytes): about 6.7 MB. 2 MB refused such a file (CodeRabbit on 1.3,
     * finding 2), so since 28.11.2026 the limit is the one rules.json has (BackupTest checks both).
     */
    static final long MAX_BYTES = Store.MAX_BYTES;
    static final String MIME = "application/json";

    /** Why a file was not loaded; each has its own message. */
    static final int NOT_OURS = 1, NEWER = 2, DAMAGED = 3, TOO_BIG = 4;

    static final class BadFile extends Exception {
        final int why;

        BadFile(int why, String detail) {
            super(detail);
            this.why = why;
        }
    }

    private LearnedBackup() {
    }

    /** "pfand-counter-learned-2026-11-19.json" for day "2026-11-19". */
    static String fileName(String day) {
        return "pfand-counter-learned-" + day + ".json";
    }

    /**
     * The learned entries a backup file holds: those parse() takes back. An entry the strict check
     * would refuse (a code from an old rules.json) stays out, or the user's own file could never be
     * loaded again (19.11.2026, G347).
     */
    static Map<String, DepositRules.Rule> exportable(Map<String, DepositRules.Rule> learned) {
        Map<String, DepositRules.Rule> out = new LinkedHashMap<String, DepositRules.Rule>();
        for (Map.Entry<String, DepositRules.Rule> e : learned.entrySet()) {
            DepositRules.Rule r = e.getValue();
            if (r == null || !isCode(e.getKey()) || r.cents < 0 || r.cents > CountSession.MAX_CENTS) continue;
            if (out.size() >= DepositRules.MAX_LEARNED) break;
            out.put(e.getKey(), r);
        }
        return out;
    }

    /** The file for `learned` (code → rule, as DepositRules.learnedList gives it), made on `day`. */
    static String export(Map<String, DepositRules.Rule> learned, String day) throws JSONException {
        JSONArray codes = new JSONArray();
        for (Map.Entry<String, DepositRules.Rule> e : exportable(learned).entrySet()) {
            DepositRules.Rule r = e.getValue();
            JSONObject c = new JSONObject();
            c.put("code", e.getKey());
            c.put("cents", r.cents);
            c.put("name", r.name == null ? "" : r.name);
            c.put("crate", r.crate);
            if (DepositRules.originMark(r.origin) != null) c.put("origin", DepositRules.originMark(r.origin));
            codes.put(c);
        }
        JSONObject o = new JSONObject();
        o.put("format", FORMAT);
        o.put("version", VERSION);
        o.put("exported", day);
        o.put("codes", codes);
        return o.toString();
    }

    /**
     * The text of a chosen file: never more than MAX_BYTES in memory, whatever size the file says
     * it has (a cloud folder may not know). Not UTF-8: damaged.
     */
    static String read(InputStream in) throws IOException, BadFile {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        long total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > MAX_BYTES) throw new BadFile(TOO_BIG, "over " + MAX_BYTES + " bytes");
            out.write(buf, 0, n);
        }
        try {
            String text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(out.toByteArray())).toString();
            return text;
        } catch (CharacterCodingException e) {
            throw new BadFile(NOT_OURS, "not UTF-8 text");
        }
    }

    /**
     * The entries of a backup file, code → rule, in the file's order. Strict: anything that is not
     * exactly this format and version, or any entry that is not right, refuses the whole file, so
     * nothing half-read goes in. The 12- and 13-digit forms of one article are one entry, the later
     * wins (as in rules.json).
     */
    static Map<String, DepositRules.Rule> parse(String raw) throws BadFile {
        if (raw == null) throw new BadFile(NOT_OURS, "empty");
        // A byte order mark, as some editors write one, is not damage.
        if (raw.startsWith("\uFEFF")) raw = raw.substring(1);
        if (raw.length() > MAX_BYTES) throw new BadFile(TOO_BIG, "over " + MAX_BYTES + " chars");
        JSONObject o;
        try {
            o = new JSONObject(raw);
        } catch (JSONException | StackOverflowError e) { // nested too deep for the reader: not ours either
            // Something else altogether (a photo, a text) is not ours; broken JSON may be.
            throw new BadFile(raw.trim().startsWith("{") && raw.contains(FORMAT) ? DAMAGED : NOT_OURS,
                    "invalid JSON"); // The parser message can include the file contents (C-017).
        }
        if (!FORMAT.equals(o.opt("format"))) throw new BadFile(NOT_OURS, "format");
        Object version = o.opt("version");
        if (!(version instanceof Integer) && !(version instanceof Long)) throw new BadFile(DAMAGED, "version");
        long v = ((Number) version).longValue();
        if (v > VERSION) throw new BadFile(NEWER, "version " + v);
        if (v != VERSION) throw new BadFile(DAMAGED, "version " + v);
        Object list = o.opt("codes");
        if (!(list instanceof JSONArray)) throw new BadFile(DAMAGED, "codes");
        JSONArray codes = (JSONArray) list;
        if (codes.length() > DepositRules.MAX_LEARNED) throw new BadFile(TOO_BIG, codes.length() + " entries");
        Map<String, DepositRules.Rule> into = new LinkedHashMap<String, DepositRules.Rule>();
        for (int i = 0; i < codes.length(); i++) {
            Object item = codes.opt(i);
            if (!(item instanceof JSONObject)) throw new BadFile(DAMAGED, "entry " + i);
            JSONObject e = (JSONObject) item;
            Object code = e.opt("code");
            if (!(code instanceof String) || !isCode((String) code)) throw new BadFile(DAMAGED, "entry " + i + ": code");
            Object cents = e.opt("cents");
            if (!(cents instanceof Integer) && !(cents instanceof Long)) throw new BadFile(DAMAGED, "entry " + i + ": cents");
            long c = ((Number) cents).longValue();
            if (c < 0 || c > CountSession.MAX_CENTS) throw new BadFile(DAMAGED, "entry " + i + ": cents " + c);
            Object name = e.opt("name");
            if (name != null && !JSONObject.NULL.equals(name) && !(name instanceof String)) {
                throw new BadFile(DAMAGED, "entry " + i + ": name");
            }
            Object crate = e.opt("crate");
            if (crate != null && !(crate instanceof Boolean)) throw new BadFile(DAMAGED, "entry " + i + ": crate");
            String key = normalized((String) code);
            String other = DepositRules.otherForm(key);
            if (other != null) into.remove(other);
            into.remove(key);   // a repeated code: the later one, at its own place
            into.put(key, new DepositRules.Rule((int) c,
                    DepositRules.cutName(name instanceof String ? (String) name : ""), true,
                    Boolean.TRUE.equals(crate), DepositRules.originOf(e.optString("origin", ""))));
        }
        return into;
    }

    /**
     * A barcode the app could have learned: a GTIN with a right check digit (8, 12, 13 or 14
     * digits) or a UPC-E as the camera reads it. Stricter than rules.json (SavedNames.isCode),
     * since a file from outside may hold anything.
     */
    static boolean isCode(String code) {
        return normalized(code) != null;
    }

    // Match typed GTINs, including padded ones, and retain valid camera-only UPC-E (C-009).
    static String normalized(String code) {
        String typed = ProductCode.typed(code);
        return typed != null ? typed : ProductCode.isUpcE(code) ? code : null;
    }

    /** A file held against what is learned now. Keys of `same` and `differ` are the learned keys. */
    static final class Preview {
        /** Not learned yet, by the file's code. */
        final Map<String, DepositRules.Rule> fresh = new LinkedHashMap<String, DepositRules.Rule>();
        /** Learned with the same amount (and crate or not) as in the file. */
        final Map<String, DepositRules.Rule> same = new LinkedHashMap<String, DepositRules.Rule>();
        /** Learned with another amount: the file's rule. */
        final Map<String, DepositRules.Rule> differ = new LinkedHashMap<String, DepositRules.Rule>();
        /** For each of `differ`: what is learned now. */
        final Map<String, DepositRules.Rule> mine = new LinkedHashMap<String, DepositRules.Rule>();
    }

    // Only accepted codes can affect rows. Save once after the complete import (C-008, C-014).
    static boolean updateList(Map<String, DepositRules.Rule> accepted,
                              java.util.function.BiPredicate<String, DepositRules.Rule> update,
                              java.util.function.BooleanSupplier save) {
        boolean changed = false;
        for (Map.Entry<String, DepositRules.Rule> e : accepted.entrySet()) {
            changed |= update.test(e.getKey(), e.getValue());
        }
        return !changed || save.getAsBoolean();
    }

    static final class Impact {
        final Map<String, DepositRules.Rule> overrides = new LinkedHashMap<>();
        int changed;
        int removed;
    }

    // Preview only the new codes that fit. Count affected rows before any are folded (C-004).
    static Impact impact(Map<String, DepositRules.Rule> apply, Map<String, DepositRules.Rule> learned, CountSession list,
                         java.util.function.Function<String, DepositRules.Rule> lookup) {
        Impact impact = new Impact();
        Map<String, DepositRules.Rule> accepted = DepositRules.accept(new LinkedHashMap<>(learned), apply);
        for (Map.Entry<String, DepositRules.Rule> e : accepted.entrySet()) {
            DepositRules.Rule old = lookup.apply(e.getKey());
            if (old != null && !old.learned && (old.cents != e.getValue().cents || old.crate != e.getValue().crate)) {
                impact.overrides.put(e.getKey(), old);
            }
        }
        for (CountSession.Line line : list.lines()) {
            DepositRules.Rule rule = accepted.get(line.code);
            if (rule == null) rule = accepted.get(DepositRules.otherForm(line.code));
            if (rule == null) continue;
            if (line.cents == rule.cents && line.crate == rule.crate) continue; // as linesFollow
            if (rule.cents == DepositRules.NONE) impact.removed++;
            else impact.changed++;
        }
        return impact;
    }

    static Preview compare(Map<String, DepositRules.Rule> learned, Map<String, DepositRules.Rule> file) {
        Preview p = new Preview();
        for (Map.Entry<String, DepositRules.Rule> e : file.entrySet()) {
            String code = e.getKey();
            String other = DepositRules.otherForm(code);
            String key = learned.containsKey(code) ? code
                    : other != null && learned.containsKey(other) ? other : null;
            DepositRules.Rule theirs = e.getValue();
            if (key == null) {
                p.fresh.put(code, theirs);
                continue;
            }
            DepositRules.Rule now = learned.get(key);
            if (now.cents == theirs.cents && now.crate == theirs.crate) {
                p.same.put(key, theirs);
            } else {
                p.differ.put(key, theirs);
                p.mine.put(key, now);
            }
        }
        return p;
    }

    /**
     * What goes into DepositRules.putAll for the user's choice: the new ones, and with
     * `useFileAmounts` the file's amount for the different ones too. A name the user already has
     * stays; the file's name fills only an empty one. Same entries are left alone.
     */
    static Map<String, DepositRules.Rule> toApply(Preview p, boolean useFileAmounts) {
        Map<String, DepositRules.Rule> out = new LinkedHashMap<String, DepositRules.Rule>(p.fresh);
        if (!useFileAmounts) return out;
        for (Map.Entry<String, DepositRules.Rule> e : p.differ.entrySet()) {
            DepositRules.Rule theirs = e.getValue();
            DepositRules.Rule now = p.mine.get(e.getKey());
            String name = now != null && now.name != null && !now.name.trim().isEmpty() ? now.name : theirs.name;
            out.put(e.getKey(), new DepositRules.Rule(theirs.cents, name, true, theirs.crate, theirs.origin));
        }
        return out;
    }

    /** The same entries with each name passed through `name`; deposit, crate and origin stay. */
    static Map<String, DepositRules.Rule> renamed(Map<String, DepositRules.Rule> from,
                                                  java.util.function.UnaryOperator<String> name) {
        Map<String, DepositRules.Rule> out = new LinkedHashMap<String, DepositRules.Rule>();
        for (Map.Entry<String, DepositRules.Rule> e : from.entrySet()) {
            DepositRules.Rule r = e.getValue();
            out.put(e.getKey(), new DepositRules.Rule(r.cents, name.apply(r.name), true, r.crate, r.origin));
        }
        return out;
    }
}
