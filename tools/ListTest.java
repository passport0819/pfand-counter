package app.pfandcounter;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

// Run with bash tools/run-public-tests.sh.
public class ListTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private static DepositRules.Rule rule(int cents) {
        return new DepositRules.Rule(cents, "test", true);
    }

    private static long sum(Stats stats) {
        long all = 0;
        for (long cents : stats.months.values()) all += cents;
        return all;
    }

    public static void main(String[] args) throws Exception {
        // C-010, C-011: legacy row and stats, then a bottle whose button code still says crate.
        Store.Skipped skipped = new Store.Skipped("test");
        CountSession list = CountSession.parse("[{\"code\":\"crate\",\"c\":150}]", skipped);
        CountSession.Line old = list.lines().get(0);
        check(old.crate && old.qty == 1 && old.bookings().get(0).month == null);
        list.setDeposit(old, 15, false);
        list.add("crate", "", 150, 1, true, CountSession.CRATE);
        list = CountSession.parse(list.toJson().toString(), skipped);
        check(list.lines().get(0).crate && !list.lines().get(1).crate);
        Stats stats = Stats.parse("{\"hand\":1,\"bottles\":{\"15\":1}}", skipped);
        check(stats.totalCents() == 15 && stats.generation == 0);
        check(stats.adjust(old.take(1), false, 15, -1) && stats.totalCents() == 0);

        // One article stays one row, whatever month or way it was counted; the statistics keep both.
        String code = "29900008";
        list = CountSession.parse("[{\"code\":\"" + code + "\",\"c\":25,\"q\":2}]", skipped);
        for (String m : new String[]{"2026-10", "2026-11"}) {
            for (boolean camera : new boolean[]{true, false}) {
                list.add(code, "", 25, 1, false, CountSession.LIST, m, camera, 0);
                stats.count(camera, false, 25, 1, m);
            }
        }
        list = CountSession.parse(list.toJson().toString(), skipped);
        check(list.lines().size() == 1);
        CountSession.Line row = list.lines().get(0);
        check(row.qty == 6 && row.bookings().size() == 5 && row.bookings().get(0).qty == 2);
        // The newest piece goes first, out of its own month and category.
        check(stats.adjust(row.take(1), false, 25, -1));
        check(stats.months.get("2026-11") == 25 && stats.scanned == 2 && stats.byHand == 1);
        // A new amount moves every piece in its own month; "+" counts in the month of the tap.
        check(stats.adjust(row.bookings().subList(1, 4), false, 25, -1));
        check(stats.adjust(row.bookings().subList(1, 4), false, 8, 1));
        check(stats.months.get("2026-10") == 16 && stats.months.get("2026-11") == 8);
        CountSession.Booking more = row.plus("2026-12", 0);
        check(stats.adjust(java.util.List.of(more), false, 8, 1) && stats.months.get("2026-12") == 8);

        // After "Clear statistics": old pieces stay out, a new one by "+" counts and comes off again.
        stats.clear();
        Store store = new Store(Path.of(args[0]).toFile());
        check(stats.save(store));
        stats = Stats.load(store);
        check(stats.generation == 1 && !stats.adjust(row.bookings(), false, 8, -1));
        check(stats.adjust(java.util.List.of(row.plus("2026-12", 1)), false, 25, 1) && stats.totalCents() == 25);
        check(stats.adjust(row.take(1), false, 25, -1) && stats.totalCents() == 0);
        check(!stats.adjust(row.take(1), false, 25, -1) && row.qty == 5);
        int all = 0;
        for (CountSession.Booking b : row.take(5)) all += b.qty;
        check(all == 5 && row.qty == 0 && row.bookings().isEmpty());

        // Two rows made equal by a new amount fold into one and keep where they were booked.
        list = new CountSession();
        list.add(code, "", 25, 1, false, CountSession.LIST, "2026-11", true, 0);
        CountSession.Line other = list.add(code, "", 15, 2, false, CountSession.LIST, "2026-10", false, 0);
        list.setDeposit(other, 25, false);
        check(list.lines().size() == 1 && list.lines().get(0).qty == 3);
        check("2026-11".equals(list.lines().get(0).take(1).get(0).month));
        // The newest pieces go first, also across camera and hand within one month and after a merge.
        list = new CountSession();
        for (boolean camera : new boolean[]{true, false, true}) {
            list.add(code, "", 25, 1, false, CountSession.LIST, "2026-11", camera, 0);
        }
        java.util.List<CountSession.Booking> taken = list.lines().get(0).take(2);
        check(taken.size() == 2 && taken.get(0).camera && !taken.get(1).camera);
        CountSession.Line newer = list.add(code, "", 15, 1, false, CountSession.LIST, "2026-11", false, 0);
        list.setDeposit(newer, 25, false);
        check(list.lines().size() == 1 && !list.lines().get(0).take(1).get(0).camera);
        // Damaged bookings cost no row: more pieces than the row has, an impossible month.
        list = CountSession.parse("[{\"code\":\"" + code + "\",\"c\":25,\"q\":1,\"booked\":["
                + "{\"month\":\"2026-10\",\"q\":5},{\"month\":\"2026-13\",\"q\":1}]}]", skipped);
        check(list.lines().get(0).qty == 1 && list.lines().get(0).bookings().get(0).month == null);

        // C-009: normalize before deduplication, reject outer cases.
        String file = "{\"format\":\"pfand-counter-learned\",\"version\":1,\"codes\":["
                + "{\"code\":\"00000029900008\",\"cents\":8},{\"code\":\"29900008\",\"cents\":15}]}";
        Map<String, DepositRules.Rule> parsed = LearnedBackup.parse(file);
        check(parsed.size() == 1 && parsed.get(code).cents == 15);
        try {
            LearnedBackup.parse(file.replace("00000029900008", "12990000000009"));
            throw new AssertionError();
        } catch (LearnedBackup.BadFile expected) {
            check(expected.why == LearnedBackup.DAMAGED);
        }

        // C-004, C-008: preview and apply must agree at the capacity limit.
        Map<String, DepositRules.Rule> mine = new LinkedHashMap<>();
        Map<String, DepositRules.Rule> incoming = new LinkedHashMap<>();
        incoming.put(code, rule(15));
        incoming.put("29900015", rule(0));
        CountSession current = new CountSession();
        current.add(code, "", 25);
        current.add("29900015", "", 8);
        LearnedBackup.Preview p = LearnedBackup.compare(mine, incoming);
        LearnedBackup.Impact impact = LearnedBackup.impact(p.fresh, mine, current,
                key -> new DepositRules.Rule(25, "test", false));
        check(impact.overrides.size() == 2 && impact.changed == 1 && impact.removed == 1);
        // Codes learned with another amount: only the button that takes the file's amounts moves rows.
        Map<String, DepositRules.Rule> known = new LinkedHashMap<>();
        known.put(code, rule(25));
        known.put("29900015", rule(8));
        LearnedBackup.Preview differ = LearnedBackup.compare(known, incoming);
        impact = LearnedBackup.impact(LearnedBackup.toApply(differ, false), known, current, known::get);
        check(impact.changed == 0 && impact.removed == 0);
        impact = LearnedBackup.impact(LearnedBackup.toApply(differ, true), known, current, known::get);
        check(impact.changed == 1 && impact.removed == 1);
        for (int i = 0; i < DepositRules.MAX_LEARNED - 1; i++) {
            String body = Integer.toString(2800000 + i);
            for (int digit = 0; digit < 10; digit++) {
                if (ProductCode.isGtin(body + digit)) mine.put(body + digit, rule(8));
            }
        }
        impact = LearnedBackup.impact(p.fresh, mine, current, key -> null);
        check(impact.changed == 1 && impact.removed == 0);
        check(DepositRules.accept(mine, incoming).keySet().equals(java.util.Set.of(code)));
        check(!mine.containsKey("29900015") && mine.get(code).cents == 15);
        // A crate instead of a bottle at the same amount is an override too.
        impact = LearnedBackup.impact(Map.of(code, new DepositRules.Rule(15, "test", true, true)), new LinkedHashMap<>(), new CountSession(),
                key -> new DepositRules.Rule(15, "test", false));
        check(impact.overrides.size() == 1);
        // C-014: both changes go into a single stats write. A no-op needs none.
        int[] writes = {0};
        Store counted = new Store(Path.of(args[0]).toFile()) {
            @Override boolean write(String name, String raw) {
                if (name.equals(Stats.FILE)) writes[0]++;
                return super.write(name, raw);
            }
        };
        Stats batch = new Stats();
        check(LearnedBackup.updateList(incoming, (key, r) -> {
            batch.count(true, false, 25, 1, "2026-10");
            return true;
        }, () -> batch.save(counted)));
        check(LearnedBackup.updateList(incoming, (key, r) -> false, () -> batch.save(counted)));
        check(writes[0] == 1 && Stats.load(counted).totalCents() == 50);
        check(!LearnedBackup.updateList(incoming, (key, r) -> true, () -> false));

        // Pieces of a list saved before months were kept come off the newest months that hold the
        // money, so the months always add up to the total (21.12.2026).
        stats = Stats.parse("{\"scanned\":5,\"bottles\":{\"25\":5},\"months\":{\"2026-10\":75,\"2026-11\":50}}", skipped);
        list = CountSession.parse("[{\"code\":\"" + code + "\",\"c\":25,\"q\":5}]", skipped);
        row = list.lines().get(0);
        check(stats.adjust(row.bookings(), false, 25, -1) && stats.adjust(row.bookings(), false, 8, 1));
        check(stats.totalCents() == 40 && sum(stats) == 40);
        stats = Stats.parse("{\"scanned\":5,\"bottles\":{\"25\":5},\"months\":{\"2026-10\":75,\"2026-11\":50}}", skipped);
        check(stats.adjust(row.take(3), false, 25, -1));
        check(stats.totalCents() == 50 && stats.months.size() == 1 && stats.months.get("2026-10") == 50);
        check(stats.adjust(row.take(1), false, 25, -1) && stats.adjust(row.bookings(), false, 25, -1));
        check(stats.adjust(row.bookings(), false, 15, 1));
        check(stats.totalCents() == 15 && sum(stats) == 15);
        // Also when a dated piece is taken back after an undated one used up its month's amount.
        stats = Stats.parse("{\"scanned\":2,\"bottles\":{\"25\":2},\"months\":{\"2026-11\":25,\"2026-12\":25}}", skipped);
        row = CountSession.parse("[{\"code\":\"" + code + "\",\"c\":25,\"q\":1}]", skipped).lines().get(0);
        check(stats.adjust(row.bookings(), false, 25, -1) && stats.adjust(row.bookings(), false, 8, 1));
        stats.count(true, false, 15, 1, "2026-12");
        check(stats.adjust(row.bookings(), false, 8, -1));
        stats.count(true, false, 15, -1, "2026-12");
        check(stats.totalCents() == 25 && sum(stats) == 25);

        // A piece the statistics never got (their save failed) takes nothing from the months either.
        stats = Stats.parse("{\"scanned\":1,\"bottles\":{\"25\":1},\"months\":{\"2026-11\":25}}", skipped);
        stats.count(true, false, 15, -1, "2026-12");
        check(stats.totalCents() == 25 && sum(stats) == 25);
        check(stats.adjust(row.bookings(), false, 8, -1) && sum(stats) == 25);

        // A list from before bookings were kept takes its pieces for scanned ones. Typed or not, scanned
        // and by hand together stay the number of bottles, also when a piece is not in here at all.
        stats = Stats.parse("{\"scanned\":0,\"hand\":3,\"bottles\":{\"25\":3},\"months\":{\"2026-11\":75}}", skipped);
        row = CountSession.parse("[{\"code\":\"" + code + "\",\"c\":25,\"q\":3}]", skipped).lines().get(0);
        check(stats.adjust(row.take(1), false, 25, -1) && stats.scanned == 0 && stats.byHand == 2);
        check(stats.adjust(row.take(2), false, 25, -1) && stats.scanned == 0 && stats.byHand == 0 && stats.isEmpty());
        stats = Stats.parse("{\"scanned\":5,\"bottles\":{\"8\":5},\"months\":{\"2026-11\":40}}", skipped);
        stats.count(true, false, 25, -5, "2026-11");
        check(stats.scanned == 5 && stats.bottleCount() == 5 && sum(stats) == 40);

        stats = Stats.parse("{\"scanned\":2,\"hand\":0,\"bottles\":{\"25\":2},\"months\":{\"2026-11\":50}}", skipped);
        stats.count(false, false, 25, -1, "2026-11");
        check(stats.scanned == 1 && stats.byHand == 0 && stats.bottleCount() == 1);

        // Numbers no use ever reaches are damage: left out, the others load, nothing overflows.
        Store.Skipped huge = new Store.Skipped("test");
        stats = Stats.parse("{\"scanned\":9223372036854775807,\"hand\":9223372036854775807,\"bottles\":{\"25\":9223372036854775807,\"15\":5},"
                + "\"crates\":{\"9000000000\":1},\"months\":{\"2026-10\":9223372036854775807,\"2026-11\":75}}", huge);
        check(huge.count == 5 && stats.totalCents() == 75 && sum(stats) == 75 && stats.scanned == 0 && stats.byHand == 0);
        stats.count(true, false, 25, 1, "2026-11");
        stats.count(false, false, 25, 1, "2026-11");
        check(stats.totalCents() == 125 && sum(stats) == 125 && stats.scanned == 1 && stats.byHand == 1);

        // A button's row keeps the name the user gave it; a barcode still takes a better one.
        list = new CountSession();
        list.add("manual-25", "Button", 25, 1, false, CountSession.HAND).name = "Mine";
        check("Mine".equals(list.add("manual-25", "Button", 25, 2, false, CountSession.HAND).name));
        // ... but a stand-in, there since the user emptied the name, gives way to the button's own.
        list.lines().get(0).name = "Stand-in";
        check("Button".equals(list.add("manual-25", "Button", 25, 1, false, CountSession.HAND, null, false, 0,
                n -> n != null && !"Stand-in".equals(n)).name));
        list.add(code, "", 25);
        check("Real".equals(list.add(code, "Real", 25).name));

        // Typed in Arabic or Persian digits as well.
        check(FastCount.quantity("\u0665") == 5 && FastCount.quantity("\u06f4\u06f1") == 41);
        check(FastCount.quantity("\u0660") == -1 && FastCount.quantity("100") == -1);

        // A file nested so deep that the JSON reader runs out of stack is refused, not a crash.
        for (String open : new String[]{"[", "{\"a\":"}) {
            try {
                LearnedBackup.parse("{\"a\":" + open.repeat(500000));
                throw new AssertionError();
            } catch (LearnedBackup.BadFile expected) {
                check(expected.why == LearnedBackup.NOT_OURS);
            }
        }
        check(skipped.count == 0);
        System.out.println("ALL TESTS PASSED");
    }
}
