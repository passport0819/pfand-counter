package app.pfandcounter;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;

// Run with bash tools/run-public-tests.sh.
public class HistoryDayTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    public static void main(String[] args) throws Exception {
        Store store = new Store(Path.of(args[0]).toFile());
        Store.Skipped skipped = new Store.Skipped(History.FILE);
        ZoneId east = ZoneOffset.ofHours(2), west = ZoneOffset.ofHours(-5);
        long now = Instant.parse("2026-10-31T23:30:00Z").toEpochMilli();
        // C-026: legacy timestamps still move with the viewer's time zone.
        String old = "{\"entries\":[{\"t\":" + now + ",\"c\":15,\"i\":1,\"k\":0}],\"pending\":" + now + "}";
        History history = History.parse(old, skipped);
        check(history.toCsv(east).contains("2026-11-01,0.15,1,0"));
        check(history.toCsv(west).contains("2026-10-31,0.15,1,0"));
        check(history.save(store));
        history = History.load(store);
        check(history.entries.get(0).day == null && history.undoReset() && history.isEmpty());

        // C-026, C-027: a clock correction changes the date, never the ID or order.
        History.Entry first = history.add(now, 2_500_000_000L, 500_000, 0, east);
        History.Entry second = history.add(now - 86_400_000, 25, 1, 0, east);
        check(second.id > first.id && second.time < first.time);
        check(history.save(store));
        history = History.load(store);
        check(history.newestFirst().get(0).date(west).equals(LocalDate.of(2026, 10, 31)));
        check(history.toCsv(east).equals(history.toCsv(west)));
        check(history.toCsv(west).endsWith("2026-11-01,25000000.00,500000,0\r\n2026-10-31,0.25,1,0\r\n"));
        check(history.totalCents() == 2_500_000_025L);
        check(history.undoReset() && history.entries.get(0).id == first.id);

        // C-025: the hidden oldest entry survives a restart and comes back exactly once.
        history.clear();
        for (int i = 0; i < History.MAX; i++) history.add(now + i, 8, 1, 0, east);
        String before = history.toCsv(west);
        history.add(now, 150, 0, 1, east);
        check(history.entries.size() == History.MAX && history.entries.get(0).time == now + 1);
        check(history.save(store));
        history = History.load(store);
        check(history.undoReset() && before.equals(history.toCsv(west)));
        check(!history.undoReset() && history.save(store));
        check(!store.read(History.FILE).contains("displaced"));
        history.add(now, 150, 0, 1, east);
        check(history.save(store));
        history.finishReset(store);
        check(!History.load(store).undoReset());
        check(!store.read(History.FILE).contains("displaced"));
        // A finished reset is over on the disk too: after a restart nothing is left to undo, so an
        // unsaved later reset cannot take this entry along.
        history = new History();
        history.add(now, 25, 1, 0, east);
        check(history.save(store));
        history.finishReset(store);
        history = History.load(store);
        check(!history.undoReset() && history.entries.size() == 1);
        // A change tried on a copy leaves the original alone.
        history.add(now, 50, 2, 0, east);
        check(history.copy().undoReset() && history.entries.size() == 2 && history.undoReset());
        check(skipped.count == 0);
        System.out.println("ALL TESTS PASSED");
    }
}
