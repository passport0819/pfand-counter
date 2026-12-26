package app.pfandcounter;

import java.nio.file.Path;
import java.text.Bidi;
import java.util.List;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.NodeList;

/** Run from the project root with bash tools/run-public-tests.sh. */
public class RulesTest {
    private static final String CODE = "4100000070044";

    public static void main(String[] args) throws Exception {
        hints();
        notDrinks();
        texts();
        codes();
        System.out.println("ALL TESTS PASSED");
    }

    private static int[] hint(int cents, String name, String pack, String label) {
        Map<String, int[]> index = MakerHint.index(Map.of(
                "4100000070013", cents, "4100000070020", cents, "4100000070037", cents));
        return MakerHint.hint(CODE, index, name, "0.5 l",
                List.of("en:beverages"), List.of(pack), List.of(label));
    }

    /** Tags as Open Food Facts files the products (25.12.2026): what may carry deposit is asked about. */
    private static void notDrinks() {
        for (List<String> drink : List.of(
                List.of("en:meals", "en:meal-replacements"),
                List.of("en:meals", "en:meal-replacements", "de:trinkmahlzeit"),
                List.of("en:meals", "en:pflanzliche trinkmahlzeit"),
                List.of("en:snacks", "en:confectioneries", "de:milchmixgetränke"),
                List.of("en:cocoa-and-its-products", "de:kakaohaltiges-milchgetränk"),
                List.of("en:snacks", "en:beverages"))) {
            check(!DrinkCheck.isClearlyNotADrink(drink), "asked about: " + drink);
        }
        for (List<String> food : List.of(
                List.of("en:snacks", "en:salty-snacks", "en:crisps"),
                List.of("en:condiments", "en:sauces", "en:ketchup"),
                List.of("en:plant-based-foods-and-beverages", "en:plant-based-foods"),
                List.of("en:plant-based-foods", "en:Pflanzliche Lebensmittel und Getränke"),
                List.of("en:meals", "en:meal-replacements", "en:snacks", "en:protein-bars"),
                List.of("en:meals", "en:meal-replacements", "en:protein-powders"),
                List.of("en:meals", "en:meal-replacements", "de:proteinriegel"),
                List.of("en:meals", "en:meal-replacements", "en:snacks"))) {
            check(DrinkCheck.isClearlyNotADrink(food), "no drink: " + food);
        }
    }

    private static int[] named(String name, List<String> categories, List<String> pack) {
        Map<String, int[]> index = MakerHint.index(Map.of(
                "4100000070013", 25, "4100000070020", 25, "4100000070037", 25));
        return MakerHint.hint(CODE, index, name, "0.5 l", categories, pack, List.of());
    }

    private static void hints() {
        // Goods to make a drink from say so in the name; wine in glass stays out whatever its cap (25.12.2026).
        for (String dry : List.of("Kaffee Bohnen", "Espresso Ganze Bohne", "Kaffeepads", "Coffee Pad decaf",
                "Ingwer-Zitrone Teebeutel", "Kräutertee, 20 Beutel", "Löslicher Kaffee", "Röstkaffee gemahlen",
                "Lungo Kapseln", "Instant-Getränk", "Getränkepulver", "Coffee Beans")) {
            check(named(dry, List.of("en:beverages"), List.of("en:pet")) == null, dry);
        }
        for (String drink : List.of("Beutelsbacher Apfelsaft", "Padua Limonade", "Eiskaffee", "Beanie Cola")) {
            check(named(drink, List.of("en:beverages"), List.of("en:pet"))[0] == 25, drink);
        }
        List<String> wine = List.of("en:beverages", "en:wines", "en:white-wines");
        check(named("Riesling", wine, List.of("en:glass", "en:aluminium", "en:bottle", "en:lid")) == null, "screw cap");
        check(named("Riesling", wine, List.of("en:glass", "en:plastic", "en:bottle", "en:cork")) == null, "plastic cork");
        check(named("Riesling", wine, List.of("en:can", "en:aluminium"))[0] == 25, "wine in a can");

        // A unanimous prefix must never override an explicit statement (C-018).
        for (String pack : List.of("en:glass", "en:can", "en:pet", "en:glass en:pet", "en:bottle")) {
            for (int cents : new int[]{8, 15, 25}) {
                for (String veto : List.of("pfandfrei", "Kein Pfand", "ohne Pfand", "no-deposit",
                        "Mehrweg Einweg", "non-reusable Mehrweg")) {
                    check(hint(cents, veto, pack, "") == null, pack + " " + veto);
                }
            }
            for (String single : List.of("Einweg", "non-reusable", "nicht wiederverwendbar")) {
                check(hint(8, single, pack, "") == null, single);
                check(hint(15, "", pack, single) == null, single);
            }
            check(hint(25, "", pack + " Mehrweg", "") == null, "reusable " + pack);
        }
        check(hint(15, "", "en:glass", "")[0] == 15, "glass control");
        check(hint(15, "", "en:pet", "Mehrweg")[0] == 15, "reusable control");
        check(hint(25, "non-reusable", "en:can", "")[0] == 25, "single control");
    }

    private static void texts() throws Exception {
        // Check the option itself, not only the explanation reached afterwards (C-021).
        for (String suffix : List.of("", "-de", "-ar", "-es", "-fa", "-fr", "-pl", "-ru", "-tr", "-uk", "-vi")) {
            Path xml = Path.of("res/values" + suffix + "/strings.xml");
            NodeList strings = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                    .parse(xml.toFile()).getElementsByTagName("string");
            boolean range = false, lengths = false;
            for (int i = 0; i < strings.getLength(); i++) {
                String key = strings.item(i).getAttributes().getNamedItem("name").getNodeValue();
                String text = strings.item(i).getTextContent();
                if (key.equals("g_d_can")) range = text.matches(".*0[.,]1\\D+3.*");
                if (key.equals("type_code_length")) lengths = text.matches(".*8\\D+12\\D+13\\D+14.*");
                // A line that starts with a German product name still runs from right to left there,
                // or its arrow points back at the old amount (26.12.2026).
                if (suffix.matches("-ar|-fa") && key.matches("backup_override|backup_example")) {
                    String line = String.format(text.replace("\\u200F", "\u200F").replace("\\u2068", "\u2068")
                            .replace("\\u2069", "\u2069"), "Limonade", "0,15€", "0,25€");
                    check(!new Bidi(line, Bidi.DIRECTION_DEFAULT_RIGHT_TO_LEFT).baseIsLeftToRight(), xml + " " + key);
                }
            }
            check(range && lengths, xml.toString());
        }
    }

    private static void codes() {
        // Only a real path and a complete application identifier may introduce a GTIN (C-022).
        String gtin = "0" + CODE;
        for (String prefix : List.of("httpXYZ/01/", "https:///01/", "https://example.invalid/?ref=/01/",
                "https://example.invalid/#/01/", "https://example.invalid/x%2F01/", "(01", "01)")) {
            check(ProductCode.fromGs1(prefix + gtin) == null, prefix);
        }
        check(ProductCode.fromGs1("01" + gtin + "junk") == null, "trailing junk");
        check(CODE.equals(ProductCode.fromGs1("HTTPS://example.invalid/a/01/" + gtin + "?x=1")), "link");
        check(CODE.equals(ProductCode.fromGs1("]Q301" + gtin + "\u001d10X")), "element");
        check(CODE.equals(ProductCode.fromGs1("(01)" + gtin + "(10)X")), "brackets");

        // Test the same normalization that the field applies to each paste (C-023).
        check(ProductCode.typedProblem(ProductCode.normalizeInput(gtin + "9")) == ProductCode.TYPED_LENGTH,
                "overlong with valid prefix");
        check(ProductCode.typed(ProductCode.normalizeInput("x" + CODE)) == null, "embedded invalid text");
        check(CODE.equals(ProductCode.normalizeInput("\t" + CODE + "\r\n")), "pasted line break");
        for (String digits : List.of("٤١٠٠٠٠٠٠٧٠٠٤٤", "۴۱۰۰۰۰۰۰۷۰۰۴۴", "4 100000 070044")) {
            check(CODE.equals(ProductCode.normalizeInput(digits)), "input normalization");
            check(CODE.equals(ProductCode.typed(digits)), "typed input");
        }
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
}
