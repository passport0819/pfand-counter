package app.pfandcounter;

import java.nio.file.Path;

// Run with bash tools/run-public-tests.sh.
public class QuantityTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    public static void main(String[] args) throws Exception {
        // C-027: single additions, the row button and full packs must respect the same limit.
        int max = CountSession.MAX_QTY;
        CountSession list = new CountSession();
        check(list.add("manual", "", 25, Integer.MAX_VALUE, false) == null && list.isEmpty());
        CountSession.Line full = list.add("manual", "", 25, max - 1, false);
        check(!full.increase(Integer.MAX_VALUE) && full.increase(1) && !full.increase(1));
        check(list.add("manual", "", 25) == null && full.qty == max);
        check(!list.fits("manual", 25, 1, false));
        check(list.fits("manual", 15, 1, false));
        CountSession.Line other = list.add("manual", "", 8, 1, false);
        check(!list.setDeposit(other, 25, false, CountSession.NOT_BLANK, null));
        check(list.lines().size() == 2 && list.itemCount() == max + 1);
        Store store = new Store(Path.of(args[0]).toFile());
        check(list.save(store));
        list = CountSession.load(store);
        check(list.itemCount() == max + 1);
        check(list.lines().get(1).qty == max);

        // The largest permitted lines overflow a signed int when combined (C-027).
        list.clear();
        Stats stats = new Stats();
        for (int i = 0; i < 5; i++) {
            list.add("pack:" + i, "", 5000, max, true);
            stats.count(false, true, 5000, max, "2026-11");
        }
        check(list.totalCents() == 2_500_000_000L && list.crateCount() == 500_000);
        check(list.breakdown("crate").equals("500000 × 50,00 crate"));
        check(stats.save(store));
        stats = Stats.load(store);
        check(stats.totalCents() == list.totalCents() && stats.months.get("2026-11") == list.totalCents());
        check(StatsChart.exact(list.totalCents()).equals("25000000,00€"));
        System.out.println("ALL TESTS PASSED");
    }
}
