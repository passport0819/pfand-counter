package app.pfandcounter;

import com.google.zxing.BarcodeFormat;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Decides whether what the camera read is a product number worth looking up — or something else
 * printed near it: a QR code with a web address, a batch code, a recycling link.
 *
 * Only a product number (GTIN) ever reaches the deposit list or Open Food Facts. Everything else
 * is dropped here, so a stray QR code costs nothing but a short hint.
 *
 * Kept free of Android types: tools/ProductCodeTest.java runs it on the computer.
 */
final class ProductCode {

    private ProductCode() {
    }

    /** GS1 Digital Link, the new QR code on packs: ".../01/04012345678901/...". */
    private static final Pattern DIGITAL_LINK = Pattern.compile("/01/([0-9]{8,14})(?:/|$)");

    /** A GS1 element string as a Data Matrix or QR code carries it: "01" + 14 digits first. */
    private static final Pattern ELEMENT_STRING = Pattern.compile(
            "^(?:\\]d2|\\]Q3|\\]C1)?(?:\\(01\\)|01)([0-9]{14})(?=$|\\u001d|\\([0-9]{2,4}\\)|[0-9]{2})");

    /**
     * The product number in a read, or null when the read holds none. Product numbers come back
     * the way the list stores them: 13 or 8 digits, 12 for UPC-A (the list lookup pads those).
     */
    static String of(BarcodeFormat format, String text) {
        if (format == null || text == null) return null;
        text = text.trim();
        switch (format) {
            case EAN_13:
            case EAN_8:
            case UPC_A:
                return isGtin(text) ? text : null;
            case UPC_E:
                // Its check digit belongs to the expanded 12-digit form, which ZXing has already
                // verified; the 8 digits on their own do not add up the EAN-8 way.
                return text.length() == 8 && allDigits(text) ? text : null;
            case QR_CODE:
            case DATA_MATRIX:
                return fromGs1(text);
            default:
                return null;
        }
    }

    /** For the test intent, which hands over bare text: digits as a barcode, anything else as a QR. */
    static String ofText(String text) {
        if (text == null) return null;
        String trimmed = text.trim();
        if (allDigits(trimmed)) return trimmed.length() != 14 && isGtin(trimmed) ? trimmed : null;
        return fromGs1(trimmed);
    }

    /** What is wrong with a barcode typed by hand (18.11.2026): nothing, its length, its last digit, or it names a case. */
    static final int TYPED_OK = 0, TYPED_LENGTH = 1, TYPED_CHECK = 2, TYPED_CASE = 3;

    // A numeric key listener may silently strip pasted digits or letters. Keep invalid
    // characters for validation and accept grouped decimal digits in any script (C-023).
    static String normalizeInput(String input) {
        if (input == null) return "";
        StringBuilder out = new StringBuilder(input.length());
        for (int i = 0; i < input.length();) {
            int c = input.codePointAt(i);
            i += Character.charCount(c);
            if (Character.isSpaceChar(c) || Character.isWhitespace(c)) continue; // a pasted line break too
            int digit = Character.digit(c, 10);
            out.appendCodePoint(digit >= 0 ? '0' + digit : c);
        }
        return out.toString();
    }

    static int typedProblem(String digits) {
        String d = normalizeInput(digits);
        int n = d.length();
        if (!allDigits(d) || (n != 8 && n != 12 && n != 13 && n != 14)) return TYPED_LENGTH;
        if (!isGtin(d)) return TYPED_CHECK;
        if (n == 14 && fromGs1("01" + d) == null) return TYPED_CASE;
        return TYPED_OK;
    }

    /**
     * A barcode typed by hand in the form a camera read of the same label gives (13, 12 or 8
     * digits; 14 digits as the GS1 QR code way), or null when typedProblem finds something.
     */
    static String typed(String digits) {
        if (typedProblem(digits) != TYPED_OK) return null;
        String d = normalizeInput(digits);
        return d.length() == 14 ? fromGs1("01" + d) : d;
    }

    /** 8, 12, 13 or 14 digits whose last digit is the GS1 check digit of the others. */
    static boolean isGtin(String code) {
        int n = code.length();
        if (n != 8 && n != 12 && n != 13 && n != 14) return false;
        if (!allDigits(code)) return false;
        int sum = 0;
        for (int i = 0; i < n - 1; i++) {
            int digit = code.charAt(i) - '0';
            sum += (n - 1 - i) % 2 == 1 ? 3 * digit : digit;
        }
        return (10 - sum % 10) % 10 == code.charAt(n - 1) - '0';
    }

    /**
     * An 8-digit UPC-E as the camera returns it (number system 0 or 1, six digits, check digit),
     * checked against the 12-digit UPC-A it stands for; isGtin cannot check it, its check digit
     * belongs to the expanded form. For backup files, which may hold any barcode the app learned
     * (19.11.2026, G347).
     */
    static boolean isUpcE(String code) {
        if (code == null || code.length() != 8 || !allDigits(code)) return false;
        char ns = code.charAt(0);
        if (ns != '0' && ns != '1') return false;
        String d = code.substring(1, 7);
        char last = d.charAt(5);
        String body;
        if (last <= '2') body = d.substring(0, 2) + last + "0000" + d.substring(2, 5);
        else if (last == '3') body = d.substring(0, 3) + "00000" + d.substring(3, 5);
        else if (last == '4') body = d.substring(0, 4) + "00000" + d.charAt(4);
        else body = d.substring(0, 5) + "0000" + last;
        return isGtin(ns + body + code.charAt(7));
    }

    /**
     * The product number inside a GS1 QR or Data Matrix code. A 14-digit GTIN of a single item
     * starts with 0 and is the EAN-13 behind it; one that starts with 1-9 names an outer case,
     * which has no bottle deposit of its own.
     */
    static String fromGs1(String text) {
        String gtin = null;
        // A query or fragment can quote someone else's product URL (C-022).
        if (text.regionMatches(true, 0, "http", 0, 4)) {
            try {
                URI uri = new URI(text);
                if (uri.getHost() == null || !("http".equalsIgnoreCase(uri.getScheme())
                        || "https".equalsIgnoreCase(uri.getScheme()))) return null;
                Matcher link = DIGITAL_LINK.matcher(uri.getRawPath());
                if (link.find()) gtin = link.group(1);
            } catch (URISyntaxException ignored) {
                return null;
            }
        } else {
            Matcher element = ELEMENT_STRING.matcher(text);
            if (element.find()) gtin = element.group(1);
        }
        if (gtin == null || !isGtin(gtin)) return null;
        if (gtin.length() < 14) return gtin.length() == 12 ? "0" + gtin : gtin;
        if (gtin.startsWith("000000")) return gtin.substring(6);   // an EAN-8
        if (gtin.startsWith("0")) return gtin.substring(1);        // an EAN-13
        return null;
    }

    private static boolean allDigits(String s) {
        if (s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }
}
