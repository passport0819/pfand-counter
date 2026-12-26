package app.pfandcounter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Offline checks for camera delivery, delayed answers and startup. Run bash tools/run-public-tests.sh. */
public class CameraLookupTest {
    private static final String CODE = "200000000004";

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }

    private static void frames() {
        // C-012: an old result must neither count nor block the first new frame.
        BarcodeScanner.Delivery delivery = new BarcodeScanner.Delivery();
        int old = delivery.generation;
        delivery.pause(true);
        check(!delivery.accept(old, true, CODE, 3000), "paused");
        check(!delivery.accept(delivery.generation, true, CODE, 3001), "still paused");
        delivery.pause(false);
        check(!delivery.accept(old, true, CODE, 3002), "dialog already closed");
        int fresh = delivery.generation;
        check(!delivery.accept(fresh, false, CODE, 3003), "stopped");
        check(delivery.accept(fresh, true, CODE, 3004), "no cooldown for dropped frames");
        check(!delivery.accept(fresh, true, CODE, 4503), "existing cooldown");
        check(delivery.accept(fresh, true, CODE, 4504), "unchanged repeat interval");
        delivery.pause(true);
        delivery.counted(CODE, 10_000);
        delivery.pause(false);
        fresh = delivery.generation;
        check(!delivery.accept(fresh, true, CODE, 10_200), "just counted in a window, still in view");
        check(delivery.accept(fresh, true, CODE, 11_500), "counts again after the usual pause");
        String other = "4000000000013";
        check(delivery.accept(fresh, true, other, 11_800), "a second bottle beside it");
        check(!delivery.accept(fresh, true, CODE, 12_100) && !delivery.accept(fresh, true, other, 12_400),
                "two bottles in view do not count in turn");
        check(delivery.accept(fresh, true, CODE, 13_000) && !delivery.accept(fresh, true, other, 13_299)
                && delivery.accept(fresh, true, other, 13_300), "each after its own pause");
        delivery.forget();
        check(delivery.accept(fresh, true, CODE, 13_301), "forgotten: at once");
        delivery.pause(true);
        delivery.pause(false);
        old = fresh;
        fresh = delivery.generation;
        check(!delivery.accept(old, true, null, 5000), "old non-product frame");
        check(delivery.accept(fresh, true, null, 5001), "new non-product frame");

        // C-013: only a failure of the current preview can trigger a camera retry.
        int[] failures = {0};
        check(BarcodeScanner.submit(() -> {}, e -> failures[0]++), "preview started");
        check(!BarcodeScanner.submit(() -> { throw new IllegalStateException(); }, e -> failures[0]++),
                "closed session rejected");
        check(!BarcodeScanner.submit(() -> { throw new IllegalArgumentException(); }, e -> failures[0]++),
                "invalid request rejected");
        check(failures[0] == 2, "one failure per rejected request");
        check(BarcodeScanner.current(true, 2, 2, true), "current preview");
        check(!BarcodeScanner.current(true, 1, 2, true), "replaced preview");
        check(!BarcodeScanner.current(true, 2, 2, false), "replaced device");
        check(!BarcodeScanner.current(false, 2, 2, true), "stopped preview");

        // The picture fills the view undistorted in every position of the screen (21.12.2026).
        float[][] views = {{1080, 1200}, {1200, 1080}, {1600, 700}, {700, 1600}};
        for (float[] v : views) {
            for (int rotation = 0; rotation < 4; rotation++) {
                float[] f = BarcodeScanner.fit(v[0], v[1], 720, 1280, rotation);
                float w = v[0] * f[0], h = v[1] * f[1];
                check(Math.abs(w / h - 720f / 1280f) < 0.001f, "undistorted");
                float shownW = rotation % 2 == 0 ? w : h, shownH = rotation % 2 == 0 ? h : w;
                check(shownW > v[0] - 0.5f && shownH > v[1] - 0.5f, "fills the view");
                check(shownW < v[0] + 0.5f || shownH < v[1] + 0.5f, "no larger than needed");
                check(f[2] == -90f * rotation, "turned back");
            }
        }

        // A null field is no name, not the word "null".
        org.json.JSONObject product = new org.json.JSONObject();
        product.put("brands", org.json.JSONObject.NULL);
        product.put("product_name", "Water");
        check(ProductLookup.text(product, "brands").isEmpty() && ProductLookup.text(product, "quantity").isEmpty(),
                "null field");
        check("Water".equals(ProductLookup.text(product, "product_name")), "text field");
    }

    private static class OfflineLookup extends ProductLookup {
        Pending request;

        @Override void dispatch(String code, Pending mine) {
            request = mine; // No worker and no network. The test delivers the answer.
        }
    }

    private static void answers(Path directory) {
        // C-015: names without a rule also suppress a request for the other form.
        SavedNames names = new SavedNames(new Store(directory.toFile()));
        check(names.needsLookup(CODE), "empty name store");
        SavedNames.Entry online = new SavedNames.Entry(CODE, "Water", false, 1);
        check(names.addSample(online), "seed saved name");
        check(!names.needsLookup("0" + CODE) && !names.needsLookup(CODE), "saved name");
        names.dropSample(online);

        // C-016: user edits made after dispatch take precedence in the list too.
        check(names.addSample(new SavedNames.Entry(CODE, "Own", true, 2)), "seed typed name");
        check("Own".equals(names.rememberAnswer("0" + CODE, "Water")), "late answer");
        check("Own".equals(names.name(CODE)), "saved name unchanged");

        OfflineLookup lookup = new OfflineLookup();
        ProductLookup.Info info = new ProductLookup.Info("Water", null, ProductLookup.Source.FOOD);
        int[] calls = {0};
        ProductLookup.Callback callback = (code, name) -> calls[0]++;
        lookup.lookup(CODE, callback);
        ProductLookup.Pending old = lookup.request;
        lookup.forgetAll();
        lookup.lookup(CODE, callback);
        ProductLookup.Pending fresh = lookup.request;
        check(old != null && fresh != null && fresh != old, "new request after deletion");
        lookup.finish(CODE, old, info);
        check(calls[0] == 0 && lookup.cached(CODE) == null, "late answer after clear");
        lookup.finish(CODE, fresh, info);
        check(calls[0] == 1 && "Water".equals(lookup.cached(CODE)), "new answer retained");
        lookup.forget("0" + CODE);
        check(lookup.cached(CODE) == null, "alternate cached form cleared");
        lookup.lookup(CODE, callback);
        lookup.forget("0" + CODE);
        lookup.finish(CODE, lookup.request, info);
        check(calls[0] == 1 && lookup.cached(CODE) == null, "single deletion while waiting");
    }

    private static void diagnostics() {
        // C-017: parser and provider messages can contain arbitrary product data.
        IOException error = new IOException(CODE + " Water", new IllegalArgumentException(CODE));
        check("backup: IOException".equals(Store.failure("backup", error)), "error class only");
        Store.Skipped skipped = new Store.Skipped("rules.json");
        skipped.entry();
        skipped.entry();
        check("rules.json: invalid entries skipped: 2".equals(skipped.summary()), "summary only");
    }

    private static void progress(Path file) throws IOException {
        // C-024: two languages, two scales. The last valid step is 3.
        String[] languages = {"de", "en"};
        for (String text : new String[]{"", "x 0 de", "-1 0 en", "4 0 de", "0 -1 de", "0 1.5 de",
                "0 1000001 de", "0 2147483648 de", "99999999999 0 de", "1 0 xyz", "1 0 de en",
                "0".repeat(65) + " 0 de"}) {
            Files.writeString(file, text);
            check(LayoutCheck.readProgress(file.toFile(), languages, 2) == null, "invalid progress");
            check(!Files.exists(file), "invalid progress deleted");
        }
        for (String text : new String[]{"0 0", "0 0 ", "3 10 en", "1 1 de"}) {
            Files.writeString(file, text);
            String[] parts = LayoutCheck.readProgress(file.toFile(), languages, 2);
            check(parts != null && parts.length == 3 && text.trim().equals(String.join(" ", parts).trim()),
                    "valid progress");
        }
    }

    public static void main(String[] args) throws IOException {
        Path directory = Files.createTempDirectory("camera-test");
        Path file = directory.resolve("pagecheck.txt");
        try {
            frames();
            answers(directory);
            diagnostics();
            progress(file);
        } finally {
            Files.deleteIfExists(file);
            Files.delete(directory);
        }
        System.out.println("ALL TESTS PASSED");
    }
}
