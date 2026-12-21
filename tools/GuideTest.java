package app.pfandcounter;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;

/**
 * Check every answer path, amount and explanation in the deposit guide.
 * Run after the release build with bash tools/run-public-tests.sh (C-040).
 */
public class GuideTest {
    private record Result(int cents, String reason) {}

    // Independent expectations: changes to the guide must be reviewed path by path (C-038).
    private static final Map<String, Result> EXPECTED = Map.ofEntries(
            Map.entry("g_o_can", new Result(25, "g_why_can")),
            Map.entry("g_o_plastic/g_o_dpg", new Result(25, "g_why_plastic_dpg")),
            Map.entry("g_o_plastic/g_o_reuse", new Result(15, "g_why_plastic_reuse")),
            Map.entry("g_o_plastic/g_o_nomark", new Result(0, "g_why_plastic_none")),
            Map.entry("g_o_glass/g_o_dpg", new Result(25, "g_why_glass_dpg")),
            Map.entry("g_o_glass/g_o_swing", new Result(15, "g_why_swing")),
            Map.entry("g_o_glass/g_o_beer", new Result(8, "g_why_beer")),
            Map.entry("g_o_glass/g_o_reuse", new Result(15, "g_why_glass_reuse")),
            Map.entry("g_o_glass/g_o_glass_none", new Result(0, "g_why_glass_none")),
            Map.entry("g_o_jar/g_o_jar_reuse", new Result(15, "g_why_jar_reuse")),
            Map.entry("g_o_jar/g_o_jar_none", new Result(0, "g_why_jar_none")),
            Map.entry("g_o_carton", new Result(0, "g_why_carton")));

    private static final Map<Integer, String> names = new HashMap<>();

    public static void main(String[] args) throws Exception {
        for (Field f : R.string.class.getFields()) names.put(f.getInt(null), f.getName());
        Map<String, Result> remaining = new HashMap<>(EXPECTED);
        walk(DepositGuide.ROOT, "", remaining, 0);
        if (!remaining.isEmpty()) throw new AssertionError("Missing paths: " + remaining.keySet());
        // The separate entry point for jars must produce exactly the same two choices.
        EXPECTED.forEach((path, result) -> {
            if (path.startsWith("g_o_jar/")) remaining.put(path, result);
        });
        walk(DepositGuide.JAR, "g_o_jar", remaining, 1);
        if (!remaining.isEmpty()) throw new AssertionError("Missing jar paths: " + remaining.keySet());
        System.out.println("Pfade: " + EXPECTED.size());
    }

    private static void walk(DepositGuide.Step step, String prefix, Map<String, Result> remaining, int depth)
            throws Exception {
        if (depth > 5) throw new AssertionError("Too deep: " + prefix);
        Object[] options = step.options;
        if (options == null) {
            Result want = remaining.remove(prefix);
            if (want == null) throw new AssertionError("Unexpected or duplicate path: " + prefix);
            Result got = new Result(step.cents, names.get(step.reason));
            if (!got.equals(want)) throw new AssertionError(prefix + ": expected " + want + ", got " + got);
            return;
        }
        if (options.length == 0) throw new AssertionError("No answers: " + prefix);
        for (Object option : options) {
            Field label = option.getClass().getDeclaredField("label");
            label.setAccessible(true);
            Field next = option.getClass().getDeclaredField("next");
            next.setAccessible(true);
            String path = (prefix.isEmpty() ? "" : prefix + "/") + names.get(label.getInt(option));
            walk((DepositGuide.Step) next.get(option), path, remaining, depth + 1);
        }
    }
}
