package app.pfandcounter;

/** The app shortcuts: which intent asks for one (AppShortcuts.request), on the laptop JVM. */
public class ShortcutTest {
    private static int failed;

    private static void check(String what, boolean ok) {
        if (!ok) {
            failed++;
            System.out.println("FAIL " + what);
        }
    }

    public static void main(String[] args) {
        for (String a : new String[]{AppShortcuts.SCAN, AppShortcuts.CHECK, AppShortcuts.CRATE}) {
            check("a shortcut: " + a, a.equals(AppShortcuts.request(a, 0x10000000)));
            // android.content.Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY
            check("not replayed from recents: " + a, AppShortcuts.request(a, 0x00100000 | 0x10000000) == null);
        }
        check("a launcher start", AppShortcuts.request("android.intent.action.MAIN", 0) == null);
        check("no action (tile)", AppShortcuts.request(null, 0) == null);
        check("another action", AppShortcuts.request("app.pfandcounter.action.RESET", 0) == null);
        for (boolean now : new boolean[]{true, false}) {
            check("check on: " + now, AppShortcuts.checkAfter(AppShortcuts.CHECK, now));
            check("scan ends check only: " + now, !AppShortcuts.checkAfter(AppShortcuts.SCAN, now));
            check("crate ends check only: " + now, !AppShortcuts.checkAfter(AppShortcuts.CRATE, now));
            check("no shortcut leaves it: " + now, AppShortcuts.checkAfter(null, now) == now);
        }
        System.out.println(failed == 0 ? "ALL TESTS PASSED" : failed + " FAILED");
        System.exit(failed == 0 ? 0 : 1);
    }
}
