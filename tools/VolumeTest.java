package app.pfandcounter;

/**
 * MakerHint.litres, the volume read from a product's quantity text: the usual spellings, and a
 * long run of digits without a unit (SonarQube java:S8786, 29.11.2026). The old pattern tried
 * every split of such a run: 1,000 digits took about 8 s, on the main thread while the
 * new-barcode window is built. Expected: "ALL TESTS PASSED".
 *
 *   javac -d out -cp <classes> tools/VolumeTest.java && java -cp out:<classes> app.pfandcounter.VolumeTest
 */
public class VolumeTest {
    static int errors = 0;

    static void same(String quantity, double want) {
        double got = MakerHint.litres(quantity);
        if (Math.abs(got - want) > 1e-9) {
            errors++;
            System.out.println("FAIL: litres(\"" + quantity + "\") = " + got + ", expected " + want);
        }
    }

    public static void main(String[] args) {
        same("0,5 l", 0.5);
        same("0.5L", 0.5);
        same("330 ml", 0.33);
        same("75cl", 0.75);
        same("1.5 Liter", 1.5);
        same("6 x 0,33 l", 0.33);
        same(".5 l", 0.5);
        same("1.2.5l", 2.5);
        same("0.33l-Dose", 0.33);
        same("1 lb", -1);
        same("500mlx", -1);
        same("1.l", -1);
        same("", -1);
        same(null, -1);

        // A run of digits with no unit after it: answered at once, not after seconds.
        StringBuilder run = new StringBuilder();
        for (int i = 0; i < 1000; i++) run.append('1');
        String longRun = run + "x 0,5 l";
        long start = System.nanoTime();
        same(longRun, 0.5);
        same(run.toString(), -1);
        StringBuilder spaces = new StringBuilder("1");
        for (int i = 0; i < 20000; i++) spaces.append(' ');
        same(spaces + "x", -1);
        same(spaces + "l", 1);
        long ms = (System.nanoTime() - start) / 1_000_000;
        if (ms > 1000) {
            errors++;
            System.out.println("FAIL: long digit and space runs took " + ms + " ms");
        }

        if (errors == 0) System.out.println("ALL TESTS PASSED");
        else System.exit(1);
    }
}
