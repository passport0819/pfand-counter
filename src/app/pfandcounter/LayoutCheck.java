package app.pfandcounter;

import android.content.Context;
import android.content.res.Configuration;
import android.text.Layout;
import android.util.Log;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;

/**
 * Checks the screens in every language without looking at the screen: each layout is inflated in
 * that language and font size, measured at the phone's width, and every text is asked whether it
 * was cut off, runs past its box, or (on a button) breaks into a second line. Works with the phone
 * locked, since nothing is drawn.
 *
 * adb shell am start -n …/app.pfandcounter.TestEntry --ez layout_check true
 * adb logcat -s PfandLayout
 */
class LayoutCheck {
    static final String TAG = "PfandLayout";

    // Validate before attachBaseContext indexes either array. Allow the phone's own language
    // (empty) or one of the app's tags. Bound the problem count well below overflow (C-024).
    static String[] readProgress(File file, String[] languages, int scales) {
        if (!file.exists()) return null;
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            long length = in.length();
            if (length <= 64) {
                byte[] bytes = new byte[(int) length];
                in.readFully(bytes);
                String[] parts = new String(bytes, StandardCharsets.UTF_8).split(" ", -1);
                if (parts.length == 2) parts = new String[]{parts[0], parts[1], ""};
                if (parts.length == 3 && parts[0].matches("[0-9]+") && parts[1].matches("[0-9]+")
                        && Integer.parseInt(parts[0]) < languages.length * scales
                        && Integer.parseInt(parts[1]) <= 1_000_000
                        && (parts[2].isEmpty() || Arrays.asList(languages).contains(parts[2]))) {
                    return parts;
                }
            }
        } catch (IOException | NumberFormatException invalid) {
            // The test may have been interrupted. Discard its progress like any invalid record.
        }
        new Store(file.getParentFile()).delete(file.getName());
        return null;
    }

    static void run(Context base, String[] languages) {
        int problems = 0;
        Addon addon = Addon.Loader.load();
        int width = base.getResources().getDisplayMetrics().widthPixels;
        float density = base.getResources().getDisplayMetrics().density;
        float[] scales = {1.0f, 1.3f};
        for (String lang : languages) {
            for (float scale : scales) {
                Configuration c = new Configuration(base.getResources().getConfiguration());
                c.setLocale(Locale.forLanguageTag(lang));
                c.fontScale = scale;
                Context ctx = new ContextThemeWrapper(base.createConfigurationContext(c), R.style.AppTheme);
                String where = lang + " x" + scale;
                problems += check(ctx, R.layout.main, width, where + " main");
                problems += mainWithUndo(ctx, width, where + " main-undo");
                problems += check(ctx, R.layout.row, width, where + " row");
                problems += rowOrigin(ctx, width, where + " row-origin");
                // Dialogs keep a margin on both sides; 24 dp each is what the platform uses on phones.
                int inDialog = width - (int) (48 * density);
                problems += measure(dialog(ctx, addon), inDialog, where + " dialog");
                // The crate window's three faces and the statistics page, filled as the app fills them.
                problems += measure(crates(ctx, 0), inDialog, where + " crates");
                problems += measure(crates(ctx, 1), inDialog, where + " crates-own");
                problems += measure(crates(ctx, 2), inDialog, where + " crates-help");
                // Crate favourites: two pinned and one used last, then the headings (FEAT-010); the picker.
                problems += measure(crates(ctx, 3), inDialog, where + " crates-favourites");
                problems += measure(quick(ctx, false), inDialog, where + " quick-qty");
                problems += measure(quick(ctx, true), inDialog, where + " quick-qty-error");
                problems += measure(stats(ctx, addon), inDialog, where + " stats");
                // Inside the page's side padding, as in Settings and About.
                problems += measure(sheetButtons(ctx, addon), inDialog - (int) (40 * density), where + " buttons");
                // Settings: the four design choices in one row, inside the page's side padding.
                problems += measure(MainActivity.themeRow(ctx, 0, null), inDialog - (int) (40 * density), where + " design");
                // Every question and every answer of "Not sure?".
                int n = 0;
                for (DepositGuide.Step step : DepositGuide.steps()) {
                    problems += measure(guide(ctx, step), inDialog, where + " guide-" + n++);
                }
            }
        }
        Log.i(TAG, "layout check done: " + problems + " problem(s) in " + languages.length
                + " languages at font scale 1.0 and 1.3");
    }

    private static int check(Context ctx, int layout, int width, String where) {
        View root = LayoutInflater.from(ctx).inflate(layout, null, false);
        fill(root, ctx);
        return measure(root, width, where);
    }

    /**
     * The main screen with lines on the list (18.11.2026): "Undo last" between "Not sure?" and
     * "Reset", which then reads "Reset" ("Undo reset" only shows on an empty list, without it).
     */
    private static int mainWithUndo(Context ctx, int width, String where) {
        View root = LayoutInflater.from(ctx).inflate(R.layout.main, null, false);
        fill(root, ctx);
        MainActivity.padRow(root, true);
        icon(root, ctx, R.id.reset, R.drawable.ic_b_trash, R.string.btn_reset);
        return measure(root, width, where);
    }

    /**
     * A row's subtitle may end in "…" (a long barcode), but the amount and where it came from must
     * show in full: the same row with only those, under a name LayoutCheck does not let off (18.11.2026).
     */
    private static int rowOrigin(Context ctx, int width, String where) {
        View root = LayoutInflater.from(ctx).inflate(R.layout.row, null, false);
        fill(root, ctx);
        TextView sub = (TextView) root.findViewById(R.id.row_sub);
        String text = sub.getText().toString();
        sub.setText(text.substring(0, text.lastIndexOf(" · ")));
        sub.setId(View.NO_ID);
        return measure(root, width, where);
    }

    /** The new-barcode window with whatever a local build adds to it, longest texts in place. */
    private static View dialog(Context ctx, Addon addon) {
        View root = LayoutInflater.from(ctx).inflate(R.layout.dialog_new, null, false);
        addon.layoutSample(ctx, root);
        fill(root, ctx);
        return root;
    }

    /** The crate window: 0 main, 1 own pack form, 2 help. Nothing is written, nothing counted. */
    private static View crates(Context ctx, int face) {
        android.widget.LinearLayout host = new android.widget.LinearLayout(ctx);
        host.setOrientation(android.widget.LinearLayout.VERTICAL);
        CrateSheet sheet = new CrateSheet(ctx, new Store(ctx), host, null);
        if (face == 3) {
            sheet.seedFavourites("water12pet", "juice6s", "beer24");
            sheet.showMain();
        } else if (face == 0) sheet.showMain();
        else if (face == 1) sheet.showForm();
        else sheet.showHelp();
        return host;
    }

    /** The quick quantity picker, with or without its error line. */
    private static View quick(Context ctx, boolean error) {
        android.widget.LinearLayout host = new android.widget.LinearLayout(ctx);
        host.setOrientation(android.widget.LinearLayout.VERTICAL);
        new QuickQuantity(ctx, host, new QuickQuantity.Listener() {
            @Override public void onQuantity(int quantity) { }
        }).show(error);
        return host;
    }

    /** One step of "Not sure?" as the guide window shows it. Choosing does nothing here. */
    private static View guide(Context ctx, DepositGuide.Step step) {
        android.widget.LinearLayout host = new android.widget.LinearLayout(ctx);
        host.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = (int) (20 * ctx.getResources().getDisplayMetrics().density);
        host.setPadding(pad, pad / 2, pad, pad / 2);
        new DepositGuide(ctx, host, new DepositGuide.Listener() {
            @Override public void onChosen(int cents) { }
            @Override public void onLeave() { }
        }).start(step);
        return host;
    }

    /** The full-width buttons of Settings and About, each with its picture, as the app makes them. */
    private static View sheetButtons(Context ctx, Addon addon) {
        android.widget.LinearLayout wrap = new android.widget.LinearLayout(ctx);
        wrap.setOrientation(android.widget.LinearLayout.VERTICAL);
        int[][] buttons = {
                {R.drawable.ic_b_book, R.string.howto_open}, {R.drawable.ic_b_info, R.string.pfand_open},
                {R.drawable.ic_b_stats, R.string.stats_open}, {R.drawable.ic_h_shop, R.string.map_open}, {R.drawable.ic_h_scan, R.string.check_open},
                {R.drawable.ic_h_lock, R.string.privacy_open}, {R.drawable.ic_b_book, R.string.report_translation},
                // Learned barcodes to a file and back, full width in Settings (19.11.2026, G347).
                {R.drawable.ic_b_save, R.string.backup_save}, {R.drawable.ic_b_load, R.string.backup_load},
        };
        for (int[] b : buttons) {
            Button button = MainActivity.sheetButton(ctx, b[0], ctx.getString(b[1]));
            wrap.addView(button);
        }
        // Settings shows them two to a row, as MainActivity.showSettings (18.11.2026: saved names
        // next to learned barcodes, About next to statistics); a local build's own button alone.
        int[][] tiles = {
                {R.drawable.ic_b_book, R.string.howto_open}, {R.drawable.ic_b_info, R.string.pfand_open},
                {R.drawable.ic_h_scan, R.string.learned_open}, {R.drawable.ic_h_list, R.string.names_open},
                {R.drawable.ic_b_stats, R.string.stats_open}, {R.drawable.ic_b_info, R.string.settings_about},
        };
        for (int i = 0; i < tiles.length; i += 2) {
            Button a = MainActivity.sheetButton(ctx, tiles[i][0], ctx.getString(tiles[i][1]));
            Button b = MainActivity.sheetButton(ctx, tiles[i + 1][0], ctx.getString(tiles[i + 1][1]));
            wrap.addView(MainActivity.pair(ctx, a, b));
        }
        if (addon.settingsLabel() != 0) {
            wrap.addView(MainActivity.sheetButton(ctx, addon.settingsIcon(), ctx.getString(addon.settingsLabel())));
        }
        return wrap;
    }

    /** The statistics page with every row it can have, and large numbers. */
    private static View stats(Context ctx, Addon addon) {
        Stats s = new Stats();
        s.since = System.currentTimeMillis();
        s.count(true, false, 25, 1234);
        s.count(false, false, 15, 567);
        s.count(true, false, 8, 890);
        s.count(false, true, 150, 45);
        s.count(false, true, 75, 3);
        android.widget.LinearLayout wrap = new android.widget.LinearLayout(ctx);
        wrap.setOrientation(android.widget.LinearLayout.VERTICAL);
        MainActivity.buildStats(ctx, wrap, s, 12345, addon, true);
        return wrap;
    }

    private static int measure(View root, int width, String where) {
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(4000, View.MeasureSpec.AT_MOST));
        root.layout(0, 0, root.getMeasuredWidth(), root.getMeasuredHeight());
        return walk(root, where);
    }

    /** Longest realistic content where the layout only holds a placeholder. */
    private static void fill(View root, Context ctx) {
        set(root, R.id.total, "123,45€");
        set(root, R.id.breakdown, "12 × 0,25  ·  8 × 0,15  ·  24 × 0,08  ·  2 × 1,50 " + ctx.getString(R.string.crate_tag));
        set(root, R.id.count, ctx.getResources().getQuantityString(R.plurals.items, 44, 44) + " · "
                + ctx.getResources().getQuantityString(R.plurals.crates, 12, 12));
        View share = root.findViewById(R.id.share);
        if (share != null) share.setVisibility(View.VISIBLE);
        set(root, R.id.row_qty, "12x");
        set(root, R.id.row_value, "12,00€");
        // A row's amount and the longest origin (18.11.2026); a long barcode after it may be cut.
        String longest = "";
        for (int o : new int[]{R.string.origin_learned, R.string.origin_list, R.string.origin_hand, R.string.origin_crate}) {
            if (ctx.getString(o).length() > longest.length()) longest = ctx.getString(o);
        }
        set(root, R.id.row_sub, "1,50€ " + ctx.getString(R.string.each) + " · " + longest + " · 4000000000006");
        // The same pictures in front of the words as the app puts there, with the longest texts.
        icon(root, ctx, R.id.reset, R.drawable.ic_b_undo, R.string.btn_undo_reset);
        icon(root, ctx, R.id.guide, R.drawable.ic_b_help, R.string.btn_guide);
        icon(root, ctx, R.id.share, R.drawable.ic_b_share, R.string.share);
        icon(root, ctx, R.id.torch, R.drawable.ic_b_torch, R.string.torch);
        icon(root, ctx, R.id.type_code, R.drawable.ic_b_keyboard, R.string.btn_type_code);
        icon(root, ctx, R.id.undo_last, R.drawable.ic_b_undo, R.string.btn_undo_last);
        // The check only banner, shown (FEAT-008).
        View banner = root.findViewById(R.id.check_banner);
        if (banner != null) banner.setVisibility(View.VISIBLE);
        View sort = root.findViewById(R.id.sort);
        if (sort != null) {
            sort.setVisibility(View.VISIBLE);
            String a = ctx.getString(R.string.sort_newest), b = ctx.getString(R.string.sort_oldest);
            MainActivity.withIcon(ctx, (TextView) sort, R.drawable.ic_b_sort, a.length() >= b.length() ? a : b);
        }
        icon(root, ctx, R.id.dlg_help, R.drawable.ic_b_help, R.string.g_open);
    }

    private static void icon(View root, Context ctx, int id, int icon, int text) {
        View v = root.findViewById(id);
        if (v instanceof TextView) MainActivity.withIcon(ctx, (TextView) v, icon, ctx.getString(text));
    }

    private static void set(View root, int id, String text) {
        View v = root.findViewById(id);
        if (v instanceof TextView) ((TextView) v).setText(text);
    }

    private static String idName(View v) {
        if (v.getId() != View.NO_ID) {
            try {
                return v.getResources().getResourceEntryName(v.getId());
            } catch (android.content.res.Resources.NotFoundException generated) {
                // an id made at run time (View.generateViewId) has no name
            }
        }
        return "text";
    }

    /** Also used on the app's real windows (MainActivity's page check). */
    static int walk(View v, String where) {
        int n = 0;
        if (v.getVisibility() != View.VISIBLE) return 0;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View child = g.getChildAt(i);
                // A text pushed down (or up) out of its row is cut off by the row, even when the
                // text itself fits its own box.
                // A scrolling view holds more than it shows on purpose.
                boolean scrolls = g instanceof android.widget.ScrollView || g instanceof android.widget.AbsListView;
                if (child instanceof TextView && child.getVisibility() == View.VISIBLE && g.getClipChildren() && !scrolls
                        && (child.getTop() < -1 || child.getBottom() > g.getHeight() + 1)) {
                    // A real window can contain product names and barcodes (C-017).
                    Log.w(TAG, where + ": " + idName(child) + " sticks out of its row ("
                            + child.getTop() + ".." + child.getBottom() + " in " + g.getHeight() + ")");
                    n++;
                    continue;
                }
                n += walk(child, where);
            }
            return n;
        }
        if (!(v instanceof TextView)) return 0;
        TextView t = (TextView) v;
        Layout l = t.getLayout();
        if (l == null || t.getText().length() == 0) return 0;
        String name = idName(v);
        int room = t.getWidth() - t.getTotalPaddingLeft() - t.getTotalPaddingRight();
        String issue = null;
        for (int i = 0; i < l.getLineCount(); i++) {
            if (l.getEllipsisCount(i) > 0) issue = "cut off";
            else if (l.getLineMax(i) > room + 1) issue = "runs past its box";
        }
        // Names of products may be cut (they end in "…" on purpose); everything else must fit.
        if ("cut off".equals(issue) && (name.equals("row_name") || name.equals("row_sub"))) issue = null;
        // The deposit choices in the new-barcode window are full-width rows: two lines there are fine.
        boolean row = name.matches("dlg_(\\d+|crate)");
        // A button written in two lines on purpose (a pack and its sum) may have exactly those.
        int meant = 1;
        for (int i = 0; i < t.getText().length(); i++) if (t.getText().charAt(i) == '\n') meant++;
        // A radio button's label may wrap like any line of text in a list.
        if (t instanceof android.widget.CompoundButton) meant = Integer.MAX_VALUE;
        // A half-width button in Settings may take two lines, not three.
        if (MainActivity.TILE.equals(t.getTag())) meant = 2;
        if (issue == null && t instanceof Button && !row && l.getLineCount() > meant) issue = "breaks into " + l.getLineCount() + " lines";
        // A line that ends inside a word without a hyphen reads as two words ("Systemstan / dard").
        // With hyphenation on, the platform draws a hyphen at such a break.
        CharSequence chars = t.getText();
        boolean hyphens = t.getHyphenationFrequency() != Layout.HYPHENATION_FREQUENCY_NONE;
        for (int i = 0; issue == null && !hyphens && i < l.getLineCount() - 1; i++) {
            int end = l.getLineEnd(i);
            if (end > 0 && end < chars.length() && Character.isLetter(chars.charAt(end - 1))
                    && Character.isLetter(chars.charAt(end))) {
                issue = "breaks inside a word";
            }
        }
        if (issue == null && t.getHeight() < l.getHeight() + t.getTotalPaddingTop() + t.getTotalPaddingBottom() - 1) {
            issue = "taller than its box";
        }
        // A label that had to shrink below 12 dp as seen on the screen (small print) is hard to read.
        float dp = t.getTextSize() / t.getResources().getDisplayMetrics().density;
        if (issue == null && t.getAutoSizeTextType() != TextView.AUTO_SIZE_TEXT_TYPE_NONE && dp < 12) {
            issue = String.format(Locale.ROOT, "shrinks to %.1f dp", dp);
        }
        if (issue == null) return 0;
        Log.w(TAG, where + ": " + name + " " + issue);
        return 1;
    }
}
