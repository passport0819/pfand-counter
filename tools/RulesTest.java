package app.pfandcounter;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.NodeList;

/** Run from the project root with bash tools/run-public-tests.sh. */
public class RulesTest {
    private static final String CODE = "4100000070044";

    public static void main(String[] args) throws Exception {
        hints();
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

    private static void hints() {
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
