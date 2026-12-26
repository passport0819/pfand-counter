package app.pfandcounter;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The one-line product name built from an online answer ("Brand Name, 0.5 l"), and the repair of
 * names an older version built with the size twice ("…, 1,5 l, 1,5 l"). Free of Android types, so
 * it can be tested on the computer (F-013, 19.11.2026).
 */
final class ProductName {
    private ProductName() {
    }

    // A name can itself contain a barcode. Keep it out of the spoken hint (C-029).
    static String spoken(String name, String fallback) {
        return name == null || name.matches("(?s).*\\p{Nd}{8,}.*") ? fallback : name;
    }

    /**
     * "Brand Name, 0.5 l": the brand only when the product name does not already say it, the size
     * only when it is not in the name already (19.11.2026: "Pfirsich, 1,5 l" came back as
     * "Pfirsich, 1,5 l, 1,5 l") and fits whole: cut off, "1,5 l" read "1," (25.12.2026). Compared
     * with Locale.ROOT: in Turkish "I" is no capital "i".
     */
    static String compose(String brands, String product, String quantity) {
        String brand = brands.contains(",") ? brands.substring(0, brands.indexOf(',')).trim() : brands.trim();
        String name = product.trim();
        if (name.isEmpty()) name = brand;
        else if (!brand.isEmpty() && !name.toLowerCase(Locale.ROOT).contains(brand.toLowerCase(Locale.ROOT))) {
            name = brand + " " + name;
        }
        if (name.isEmpty()) return null;
        String q = quantity.trim();
        if (!q.isEmpty() && !q.equalsIgnoreCase("null") && name.length() + 2 + q.length() <= MAX
                && !hasQuantity(name, q)) name = name + ", " + q;
        name = cut(oneLine(name).trim(), MAX);
        return name.isEmpty() ? null : name;
    }

    /** What compose() returns at most: a line on the screen. */
    private static final int MAX = 60;
    private static final Pattern ENTITY = Pattern.compile("&(quot|apos|amp|lt|gt|nbsp|#[0-9]{1,6});");

    /**
     * Open Food Facts keeps some signs as in a web page: a quotation mark as "&quot;". Here they are
     * the signs again, each once ("&amp;quot;" is "&quot;"). As plain() in tools/seed-build.py.
     */
    static String plain(String s) {
        if (s.indexOf('&') < 0) return s;
        Matcher m = ENTITY.matcher(s);
        StringBuffer b = new StringBuffer();
        while (m.find()) m.appendReplacement(b, Matcher.quoteReplacement(sign(m.group(1))));
        return m.appendTail(b).toString();
    }

    private static String sign(String entity) {
        switch (entity) {
            case "quot": return "\"";
            case "apos": return "'";
            case "amp": return "&";
            case "lt": return "<";
            case "gt": return ">";
            case "nbsp": return " ";
            default:
                int code = Integer.parseInt(entity.substring(1));
                boolean half = code >= Character.MIN_SURROGATE && code <= Character.MAX_SURROGATE;
                return code < 32 || half ? " " : new String(Character.toChars(code));
        }
    }

    /**
     * `s` with a space for every control character, line or paragraph separator and direction
     * override: those would also turn the amounts next to the name. The marks and joiners Persian
     * and Arabic names need are others and stay.
     */
    static String oneLine(String s) {
        StringBuilder b = null;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isISOControl(c) || c == '\u2028' || c == '\u2029'
                    || (c >= '\u202A' && c <= '\u202E') || (c >= '\u2066' && c <= '\u2069')) {
                if (b == null) b = new StringBuilder(s);
                b.setCharAt(i, ' ');
            }
        }
        return b == null ? s : b.toString();
    }

    /** At most `max` characters of `s`, and never half of one that takes two (an emoji). */
    static String cut(String s, int max) {
        if (s.length() <= max) return s;
        return s.substring(0, Character.isHighSurrogate(s.charAt(max - 1)) ? max - 1 : max);
    }

    /**
     * True when `text` already holds `quantity`, compared loosely: "1.5l" is "1,5 L". It must
     * stand on its own, not inside a longer number ("10,5 l" does not hold "0,5 l") and not as the
     * start of a word ("Soda 1 Lemon" does not hold "1 l"; review nit, 19.11.2026).
     */
    static boolean hasQuantity(String text, String quantity) {
        int[] where = new int[text.length()];
        String t = loose(text, where), q = loose(quantity, null);
        if (q.isEmpty()) return false;
        for (int at = t.indexOf(q); at >= 0; at = t.indexOf(q, at + 1)) {
            char before = at == 0 ? ' ' : t.charAt(at - 1);
            // A point after a digit is a decimal point ("1.0,5"); after a letter it was a comma ("Pfirsich,1,5").
            boolean inNumber = Character.isDigit(before)
                    || (before == '.' && at >= 2 && Character.isDigit(t.charAt(at - 2)));
            // What follows in the original text, spaces counted: a letter or digit means a longer word.
            int next = where[at + q.length() - 1] + 1;
            boolean inWord = next < text.length() && Character.isLetterOrDigit(text.charAt(next));
            if (!inNumber && !inWord) return true;
        }
        return false;
    }

    /**
     * Lower case without spaces, a decimal comma as a point. `where`, when given, gets for each
     * kept character its place in `s`.
     */
    private static String loose(String s, int[] where) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) continue;
            if (where != null) where[b.length()] = i;
            String low = String.valueOf(c).toLowerCase(Locale.ROOT);
            b.append(c == ',' ? "." : low.length() == 1 ? low : String.valueOf(c));
        }
        return b.toString();
    }

    /** What an older version saved wrong, put right (plain, oneLine, undoubled); null when nothing was. */
    static String repaired(String name) {
        if (name == null) return null;
        String plain = oneLine(plain(name)), once = undoubled(plain);
        return once != null ? once : plain.equals(name) ? null : plain;
    }

    /**
     * A name an older version built with its size twice, without the second one ("Water, 1,5 l,
     * 1,5 l" → "Water, 1,5 l"); null when there is nothing to take away. Only a last part with a
     * digit in it that the rest already holds goes, the way compose() now leaves it off. Applied
     * to its own result it finds nothing more, so running it again changes nothing.
     */
    static String undoubled(String name) {
        if (name == null) return null;
        String fixed = name;
        while (true) {
            int cut = fixed.lastIndexOf(", ");
            if (cut <= 0) break;
            String rest = fixed.substring(0, cut), last = fixed.substring(cut + 2).trim();
            if (last.isEmpty() || !hasDigit(last) || !hasQuantity(rest, last)) break;
            fixed = rest;
        }
        return fixed.equals(name) ? null : fixed;
    }

    private static boolean hasDigit(String s) {
        for (int i = 0; i < s.length(); i++) if (Character.isDigit(s.charAt(i))) return true;
        return false;
    }
}
