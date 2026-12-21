package app.pfandcounter;

import com.google.zxing.BarcodeFormat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

/**
 * ProductCode on the computer: single cases, then every barcode of the shipped list.
 *
 * Run after the release build with bash tools/run-public-tests.sh (C-040).
 */
public class ProductCodeTest {

    // Shipped bottle deposits and the explicit ask marker (C-037).
    private static final Set<String> AMOUNTS = Set.of("8", "15", "25", "?");
    private static int failures = 0;

    public static void main(String[] args) throws Exception {
        BarcodeFormat ean13 = BarcodeFormat.EAN_13, qr = BarcodeFormat.QR_CODE;

        same(ProductCode.of(ean13, "4000000000006"), "4000000000006", "EAN-13");
        same(ProductCode.of(BarcodeFormat.EAN_8, "96385074"), "96385074", "EAN-8");
        same(ProductCode.of(BarcodeFormat.UPC_A, "036000291452"), "036000291452", "UPC-A");
        same(ProductCode.of(BarcodeFormat.UPC_E, "01234565"), "01234565", "UPC-E as ZXing hands it over");
        same(ProductCode.of(ean13, "4000000000007"), null, "EAN-13 with a wrong check digit");
        same(ProductCode.of(ean13, "40000000000"), null, "too short");
        same(ProductCode.of(BarcodeFormat.CODE_128, "4000000000006"), null, "right digits, wrong kind of code");
        same(ProductCode.of(BarcodeFormat.ITF, "04000000000006"), null, "ITF-14 on an outer case");

        same(ProductCode.of(qr, "https://www.example-brauerei.de/nachhaltigkeit?id=6847025525"), null, "web-address QR");
        same(ProductCode.of(qr, "http://mehrweg.org/p/7965266242"), null, "web-address QR with digits");
        same(ProductCode.of(qr, "https://qr.gs1.de/01/08614872409"), null, "'/01/' with 11 digits");
        same(ProductCode.of(qr, "WIFI:S:home;T:WPA;P:secret;;"), null, "some other QR");
        same(ProductCode.of(qr, "4000000000006"), null, "bare digits inside a QR are not GS1");
        same(ProductCode.of(qr, "https://id.gs1.org/01/04000000000006"), "4000000000006", "GS1 Digital Link");
        same(ProductCode.of(qr, "https://brand.example/01/04000000000006/10/L123?17=270101"),
                "4000000000006", "Digital Link on a brand domain, with batch and date");
        same(ProductCode.of(qr, "https://id.gs1.org/01/04000000000007"), null, "Digital Link, wrong check digit");
        same(ProductCode.of(qr, "https://id.gs1.org/01/14000000000003"), null, "Digital Link of an outer case");
        same(ProductCode.of(qr, "https://id.gs1.org/01/00000096385074"), "96385074", "Digital Link of an EAN-8");
        same(ProductCode.of(BarcodeFormat.DATA_MATRIX, "]d20104000000000006\u001d10L123"), "4000000000006",
                "GS1 Data Matrix element string");
        same(ProductCode.of(BarcodeFormat.DATA_MATRIX, "(01)04000000000006(17)270101"), "4000000000006",
                "element string in brackets");

        same(ProductCode.ofText("4000000000006"), "4000000000006", "test intent, digits");
        same(ProductCode.ofText("https://example.com/"), null, "test intent, web address");
        same(ProductCode.ofText("https://id.gs1.org/01/04000000000006"), "4000000000006", "test intent, Digital Link");
        same(ProductCode.ofText("HTTPS://ID.GS1.ORG/01/04000000000006"), "4000000000006",
                "Digital Link in capitals, as a compact QR code holds it (F-022)");
        same(ProductCode.ofText("4299999999983"), "4299999999983", "test barcode used on the phone before");

        // Typed by hand (18.11.2026): the same numbers a scan of the label gives, or why not.
        same(ProductCode.typed("4000000000006"), "4000000000006", "typed EAN-13");
        same(ProductCode.typed(" 96385074 "), "96385074", "typed EAN-8, spaces around");
        same(ProductCode.typed("036000291452"), "036000291452", "typed UPC-A");
        same(ProductCode.typed("04000000000006"), "4000000000006", "typed 14 digits of a single item");
        same(ProductCode.typed("00000096385074"), "96385074", "typed 14 digits of an EAN-8");
        same(ProductCode.typed("4000000000007"), null, "typed, wrong check digit");
        same(ProductCode.typed("14000000000003"), null, "typed outer case");
        same(ProductCode.typed("400000000000"), null, "typed, a digit missing");
        same(String.valueOf(ProductCode.typedProblem("4000000000007")), String.valueOf(ProductCode.TYPED_CHECK),
                "typed wrong check digit is called a check digit problem");
        same(String.valueOf(ProductCode.typedProblem("40000000000")), String.valueOf(ProductCode.TYPED_LENGTH),
                "typed 11 digits is called a length problem");
        same(String.valueOf(ProductCode.typedProblem("")), String.valueOf(ProductCode.TYPED_LENGTH), "typed nothing");
        same(String.valueOf(ProductCode.typedProblem("4000a00000006")), String.valueOf(ProductCode.TYPED_LENGTH), "typed a letter");
        same(String.valueOf(ProductCode.typedProblem("14000000000003")), String.valueOf(ProductCode.TYPED_CASE),
                "typed outer case is called a case");

        listChecks();
        Path file = Path.of(args.length == 0 ? "res/raw/deposits.tsv" : args[0]);
        try (BufferedReader in = Files.newBufferedReader(file)) {
            System.out.println("Verified list rows: " + list(in));
        }

        System.out.println(failures == 0 ? "ALL TESTS PASSED" : failures + " TEST(S) FAILED");
        if (failures > 0) System.exit(1);
    }

    // A bad row must fail the release check, even when all other rows scan correctly (C-037).
    private static int list(BufferedReader in) throws IOException {
        Set<String> seen = new HashSet<>();
        int row = 0;
        for (String line; (line = in.readLine()) != null; ) {
            row++;
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] fields = line.split("\t", -1);
            if (fields.length != 3) throw new IllegalArgumentException("Expected three columns at row " + row);
            String code = fields[0];
            if ((code.length() != 8 && code.length() != 13) || !ProductCode.isGtin(code))
                throw new IllegalArgumentException("Invalid code at row " + row);
            if (!seen.add(code)) throw new IllegalArgumentException("Duplicate code at row " + row);
            if (!AMOUNTS.contains(fields[1]))
                throw new IllegalArgumentException("Invalid amount at row " + row);
            BarcodeFormat format = code.length() == 8 ? BarcodeFormat.EAN_8 : BarcodeFormat.EAN_13;
            String gtin14 = "00000000000000".substring(code.length()) + code;
            if (!code.equals(ProductCode.of(format, code)) ||
                    !code.equals(ProductCode.of(BarcodeFormat.QR_CODE, "https://example.org/01/" + gtin14)))
                throw new IllegalArgumentException("Scan mismatch at row " + row);
        }
        if (seen.isEmpty()) throw new IllegalArgumentException("Empty list");
        return seen.size();
    }

    private static void listChecks() throws IOException {
        String code = "4000000000006";
        String row = code + "\t25\tSample\n";
        String ask = code + "\t?\t\n";
        if (list(new BufferedReader(new StringReader(ask))) != 1) throw new AssertionError("Ask row");
        rejects("", "Empty list");
        rejects("# Header\n\n", "Empty list");
        // Corrupt the check digit only for this negative case (C-037).
        rejects(code.substring(0, 12) + "7\t25\tSample\n", "Invalid code");
        rejects(row + ask, "Duplicate code");
        rejects(code + "\t26\tSample\n", "Invalid amount");
        rejects(code + "\t25\n", "Expected three columns");
    }

    private static void rejects(String text, String reason) throws IOException {
        try {
            list(new BufferedReader(new StringReader(text)));
            throw new AssertionError("Expected rejection: " + reason);
        } catch (IllegalArgumentException ex) {
            if (!ex.getMessage().startsWith(reason)) throw ex;
        }
    }

    private static void same(String actual, String expected, String what) {
        boolean ok = expected == null ? actual == null : expected.equals(actual);
        if (!ok) failures++;
        System.out.println((ok ? "OK   " : "FAIL ") + what + " -> " + actual);
    }
}
