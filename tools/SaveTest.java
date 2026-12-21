package app.pfandcounter;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

// Run with bash tools/run-public-tests.sh.
public class SaveTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        Store store = new Store(dir.toFile());
        // C-001: a failed replacement cannot consume the old list.
        Files.writeString(dir.resolve("undo.json"), "kept");
        check(!store.replaceList(() -> false, () -> store.delete("undo.json")));
        check("kept".equals(store.read("undo.json")));
        check(store.replaceList(() -> store.write("current.json", store.read("undo.json")),
                () -> store.delete("undo.json")));
        check(!store.exists("undo.json") && "kept".equals(store.read("current.json")));

        // C-002: the provider accepts the data but rejects the close.
        ByteArrayOutputStream out = new ByteArrayOutputStream() {
            @Override public void close() throws IOException { throw new IOException("close"); }
        };
        try {
            OutputOpen.write(mode -> out, stream -> stream.write(1));
            throw new AssertionError();
        } catch (IOException expected) {
            check(out.size() == 1 && "close".equals(expected.getMessage()));
        }

        // C-003: absence, a read error, malformed content and explicit choices.
        check(!store.switchOn("missing", true));
        Files.createDirectory(dir.resolve("bad"));
        check(store.switchOn("bad", true) && !store.switchOn("bad", false));
        for (String value : new String[]{"", "x", "0", "1"}) {
            check(store.write("flag", value));
            check(store.switchOn("flag", true) == !value.equals("0"));
            check(store.switchOn("flag", false) == value.equals("1"));
        }

        // C-006: only a successful deletion may remove the backup.
        check(!store.saveDeletion("flag", () -> false) && store.exists("flag.bak"));
        check(store.saveDeletion("flag", () -> store.write("flag", "")) && !store.exists("flag.bak"));

        // Deleting everything takes the copies of a damaged file along, a failed deletion takes none.
        Files.writeString(dir.resolve("flag.damaged"), "old");
        Files.writeString(dir.resolve("flag.damaged.3"), "old");
        check(!store.saveAllDeleted("flag", () -> false) && store.exists("flag.damaged"));
        check(store.saveAllDeleted("flag", () -> store.write("flag", "")));
        check(!store.exists("flag.damaged") && !store.exists("flag.damaged.3") && !store.exists("flag.bak"));

        // C-006: exercise the name store itself as well as the backup guard.
        SavedNames names = new SavedNames(store);
        names.now = 1;
        check(names.remember("29900008", "Water", true));
        check(names.remember("29900015", "Juice", true));
        Store failed = new Store(dir.toFile()) {
            @Override boolean write(String name, String raw) { return false; }
        };
        SavedNames loaded = new SavedNames(failed);
        check(!loaded.remove("29900008") && loaded.clear() < 0);
        check(loaded.size() == 2 && "Water".equals(loaded.name("29900008")));
        check(store.exists("names.json.bak") && new SavedNames(store).size() == 2);
        check(names.clear() == 2 && !store.exists("names.json.bak"));

        // C-007: fail between writes in both directions.
        StringBuilder order = new StringBuilder();
        check(!Store.saveCount(0, 25, () -> order.append('L').isEmpty(), () -> order.append('S').isEmpty()));
        check(order.toString().equals("L"));
        check(!Store.saveCount(25, 0, () -> order.append('L').isEmpty(), () -> order.append('S').isEmpty()));
        check(order.toString().equals("LS"));
        check(Store.saveCount(0, 25, () -> order.append('L') != null, () -> order.append('S') != null));
        check(order.toString().equals("LSLS"));
        System.out.println("ALL TESTS PASSED");
    }
}
