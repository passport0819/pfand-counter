package app.pfandcounter;

import java.util.Locale;

/**
 * The one-line product name built from an online answer ("Brand Name, 0.5 l"), and the repair of
 * names an older version built with the size twice ("…, 1,5 l, 1,5 l"). Free of Android types, so
 * it can be tested on the computer (F-013, 19.11.2026).
 */
final class ProductName {
    // A name can itself contain a barcode. Keep it out of the spoken hint (C-029).
    static String spoken(String name, String fallback) {
        return name == null || name.matches("(?s).*\\p{Nd}{8,}.*") ? fallback : name;
    }


    private ProductName() {
    }

    /**
     * "Brand Name, 0.5 l": the brand only when the product name does not already say it, the size
     * only when it is not in the name already (19.11.2026: "Pfirsich, 1,5 l" came back as
     * "Pfirsich, 1,5 l, 1,5 l"). Compared with Locale.ROOT: in Turkish "I" is no capital "i".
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
        if (!q.isEmpty() && !q.equalsIgnoreCase("null") && !hasQuantity(name, q)) name = name + ", " + q;
        return name.length() > 60 ? name.substring(0, 60) : name;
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
