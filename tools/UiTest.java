package app.pfandcounter;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.NodeList;

// Run with bash tools/run-public-tests.sh.
public class UiTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    public static void main(String[] args) throws Exception {
        // C-028: small amounts stay visible. The spoken text never rounds.
        check(StatsChart.label(1).equals("0,01€") && StatsChart.label(25).equals("0,25€"));
        check(StatsChart.label(99).equals("0,99€") && StatsChart.label(150).equals("2€"));
        check(StatsChart.description(new String[]{"A", "B"}, new long[]{25, 149})
                .equals("A: 0,25€. B: 1,49€. "));
        // C-029: even the name may have been entered as digits.
        check(ProductName.spoken("Water", "?").equals("Water"));
        check(ProductName.spoken("Water 29900008", "?").equals("?"));
        // C-031: accept Arabic and Persian decimal digits but keep rejecting extra cents.
        check(CrateSheet.cents("٠٫١٥") == 15 && CrateSheet.cents("۱,۵۰") == 150);
        check(CrateSheet.cents("۲.۵ €") == 250 && CrateSheet.cents("٠٫٠٠١") == -1);
        // C-032: forgotten overrides fall back to the shipped amount, even for an alias.
        var shipped = Map.of("0200000000004", new DepositRules.Rule(25, "Water", false));
        check(DepositRules.shippedRule(shipped, "200000000004").cents == 25);
        check(DepositRules.shippedRule(shipped, "29900008") == null);

        // C-029, C-032, C-033: render the new text in every language with just the intended data.
        for (String suffix : List.of("", "-de", "-ar", "-es", "-fa", "-fr", "-pl", "-ru", "-tr", "-uk", "-vi")) {
            Path xml = Path.of("res/values" + suffix + "/strings.xml");
            NodeList entries = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                    .parse(xml.toFile()).getElementsByTagName("string");
            int tested = 0;
            for (int i = 0; i < entries.getLength(); i++) {
                String key = entries.item(i).getAttributes().getNamedItem("name").getNodeValue();
                String value = entries.item(i).getTextContent();
                switch (key) {
                    case "history_note" -> {
                        String shown = String.format(Locale.ROOT, value, History.MAX);
                        check(shown.contains("500"));
                        if (suffix.equals("-de")) check(shown.contains("Gerätesicherung"));
                        tested++;
                    }
                    case "say_similar", "forgotten_list" -> {
                        check(String.format(Locale.ROOT, value, "sample").contains("sample"));
                        tested++;
                    }
                }
            }
            check(tested == 3);
        }
        System.out.println("ALL TESTS PASSED");
    }
}
