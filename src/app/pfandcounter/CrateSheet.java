package app.pfandcounter;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.radiobutton.MaterialRadioButton;
import com.google.android.material.textfield.TextInputEditText;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Everything behind "+Crate", in one window whose content is swapped (a window opened from a
 * window blocked the input before, see MainActivity.openLater): the crate deposit, one empty
 * crate, a full crate with its bottles in one tap, the user's own packs, and "help me decide".
 *
 * Sources, read 28.09.2026:
 *  - Wikipedia „Getränkekiste“ (de.wikipedia.org/wiki/Getränkekiste): crates carry their own
 *    deposit, "in der Regel mit 1,50 €"; a crate that splits into halves pays half per half
 *    (0,75 €); beer 20 × 0,5 l and 24 × 0,33 l; water 12 × 0,75 l, 6 × 1,5 l and 12 × 1 l PET;
 *    juice 6 × 0,75 l and 6 × 1 l.
 *  - Verbraucherzentrale „Mehrweg oder Einweg: Wichtige Unterschiede beim Pfand“: some crates
 *    hold single-use bottles, often with the PET-Cycle mark; a broken bottle does not let the
 *    shop refuse the crate, only that bottle's deposit may be kept back.
 * The bottle amounts of the presets are the usual reusable ones the app uses everywhere
 * (0,08 beer, 0,15 the rest); "Deposit per bottle" overrides them.
 */
final class CrateSheet {

    interface Listener {
        void onEmptyCrate(int crateCents);
        void onFullCrate(Pack pack, int bottleCents, int crateCents);
    }

    /** A crate of bottles: a preset from the sources above, or one the user saved. */
    static final class Pack {
        final String key;
        final String name;
        final int bottles;
        /** Litres per bottle, 0 when not known (the user's own packs). */
        final double litres;
        final int bottleCents;
        /** The user's own crate amount; -1 for presets, which take the chosen crate deposit. */
        final int crateCents;

        Pack(String key, String name, int bottles, double litres, int bottleCents, int crateCents) {
            this.key = key;
            this.name = name;
            this.bottles = bottles;
            this.litres = litres;
            this.bottleCents = bottleCents;
            this.crateCents = crateCents;
        }

        boolean own() {
            return crateCents >= 0;
        }

        /** "Beer · 20 × 0,5 l", in the reader's decimal writing. An own pack has no size, so just its
         *  name: the line below already starts with the bottle count. */
        String label() {
            return label(Locale.getDefault());
        }

        /** As above, with the decimal writing of `locale`. */
        String label(Locale locale) {
            String size = size(locale);
            return size == null ? name : name + " · " + size;
        }

        /** "20 × 0,5 l", or null for an own pack, which has no size (19.11.2026, for "Undo last"). */
        String size(Locale locale) {
            if (litres <= 0) return null;
            NumberFormat f = NumberFormat.getNumberInstance(locale);
            f.setMaximumFractionDigits(2);
            return bottles + " × " + f.format(litres) + " l";
        }
    }

    /** The crate amount chosen last, in cents. */
    static final String CRATE_FILE = "crate.txt";
    /** The user's own packs, as a JSON array. */
    static final String PACKS_FILE = "packs.json";
    /** Upper bound for a typed amount: no crate costs more than this. */
    private static final int MAX_CENTS = 5000;
    private static final int MAX_BOTTLES = 60;
    private static final int MAX_NAME = 40;
    /** The second tap of a double tap comes sooner than this; it does not answer a question just asked. */
    private static final long DOUBLE_TAP_MS = 400;
    private static final int[] BOTTLE_VALUES = {DepositRules.REUSABLE_SMALL, DepositRules.REUSABLE,
            DepositRules.SINGLE_USE};

    private final Context context;
    private final Store store;
    private final LinearLayout host;
    private final Listener listener;
    private final List<Pack> own = new ArrayList<Pack>();
    /** Pinned crates and the one used last (FEAT-010, 25.11.2026). */
    private FastCount.Favourites favs = new FastCount.Favourites();
    private int crateCents;
    /** 0 = each pack's own bottle amount, else the amount picked under "Deposit per bottle". */
    private int bottleOverride;
    private boolean crateValid = true;
    /** Set by the first count: a quick second tap before the window is gone counts nothing (W F-009). */
    private boolean counted;
    private Button emptyButton;
    private TextView emptyHint;
    private LinearLayout rows;

    CrateSheet(Context context, Store store, LinearLayout host, Listener listener) {
        this.context = context;
        this.store = store;
        this.host = host;
        this.listener = listener;
        crateCents = crateValue(store);
        loadOwn();
        FastCount.Favourites f = store.load(FastCount.FAVOURITES_FILE, FastCount.Favourites::parse);
        if (f != null) favs = f;
    }

    /** Page check only: pins two crates and marks a third as used last, nothing is saved. */
    void seedFavourites(String pinA, String pinB, String last) {
        favs = new FastCount.Favourites();
        favs.togglePin(pinA);
        favs.togglePin(pinB);
        favs.used(last);
    }

    private void saveFavourites() {
        store.write(FastCount.FAVOURITES_FILE, favs.toJson());
    }

    /** The crate amount chosen last; 1,50 € until the user picks another. */
    static int crateValue(Store store) {
        try {
            int c = Integer.parseInt(String.valueOf(store.read(CRATE_FILE)).trim());
            if (c >= 0 && c <= MAX_CENTS) return c;
        } catch (NumberFormatException ignored) {
            // nothing chosen yet
        }
        return DepositRules.CRATE;
    }

    List<Pack> presets() {
        return presets(context);
    }

    /** The preset crates, named in the language of `context`. */
    static List<Pack> presets(Context context) {
        List<Pack> p = new ArrayList<Pack>();
        p.add(new Pack("beer20", context.getString(R.string.c_beer), 20, 0.5, DepositRules.REUSABLE_SMALL, -1));
        p.add(new Pack("beer24", context.getString(R.string.c_beer), 24, 0.33, DepositRules.REUSABLE_SMALL, -1));
        p.add(new Pack("water12", context.getString(R.string.c_water), 12, 0.75, DepositRules.REUSABLE, -1));
        p.add(new Pack("water12pet", context.getString(R.string.c_water_pet), 12, 1.0, DepositRules.REUSABLE, -1));
        p.add(new Pack("water6", context.getString(R.string.c_water), 6, 1.5, DepositRules.REUSABLE, -1));
        p.add(new Pack("juice6s", context.getString(R.string.c_juice), 6, 0.75, DepositRules.REUSABLE, -1));
        p.add(new Pack("juice6", context.getString(R.string.c_juice), 6, 1.0, DepositRules.REUSABLE, -1));
        return p;
    }

    /** Every page starts at its top, wherever the one before was scrolled to. */
    private void newPage() {
        host.removeAllViews();
        MainActivity.scrollToTop(host);
    }

    // --- the main panel -----------------------------------------------------

    void showMain() {
        crateValid = true; // the page shows the last valid amount, whatever was typed before
        newPage();
        host.addView(heading(R.string.c_value));
        final RadioGroup values = new RadioGroup(context);
        final RadioButton usual = radio(context.getString(R.string.c_value_usual, MainActivity.money(DepositRules.CRATE)));
        final RadioButton half = radio(context.getString(R.string.c_value_half, MainActivity.money(DepositRules.HALF_CRATE)));
        final RadioButton other = radio(context.getString(R.string.c_value_other));
        values.addView(usual);
        values.addView(half);
        values.addView(other);
        host.addView(values);
        final EditText typed = amountField();
        final View typedBox = MainActivity.boxed(context, typed, R.string.c_value_hint);
        host.addView(typedBox, full(4));
        if (crateCents == DepositRules.CRATE) values.check(usual.getId());
        else if (crateCents == DepositRules.HALF_CRATE) values.check(half.getId());
        else {
            values.check(other.getId());
            typed.setText(plain(crateCents));
        }
        typedBox.setVisibility(values.getCheckedRadioButtonId() == other.getId() ? View.VISIBLE : View.GONE);
        values.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(RadioGroup group, int id) {
                typedBox.setVisibility(id == other.getId() ? View.VISIBLE : View.GONE);
                if (id == usual.getId()) setCrate(DepositRules.CRATE);
                else if (id == half.getId()) setCrate(DepositRules.HALF_CRATE);
                else {
                    typed.requestFocus();
                    setCrate(cents(typed.getText().toString()));
                }
            }
        });
        typed.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                if (values.getCheckedRadioButtonId() == other.getId()) setCrate(cents(s.toString()));
            }
        });

        emptyButton = button(true);
        emptyButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (counted) return;
                if (!crateValid) return;
                counted = true;
                listener.onEmptyCrate(crateCents);
            }
        });
        host.addView(emptyButton, full(2));
        // A mixed crate (FEAT-002, 25.11.2026): the empty crate alone, then scan each bottle.
        emptyHint = dim(R.string.c_empty_hint);
        host.addView(emptyHint, full(8));

        host.addView(heading(R.string.c_full));
        host.addView(dim(R.string.c_full_hint));
        host.addView(small(R.string.c_bottle));
        final int[] choices = {0, DepositRules.REUSABLE_SMALL, DepositRules.REUSABLE, DepositRules.SINGLE_USE};
        String[] names = {context.getString(R.string.c_bottle_listed), MainActivity.money(choices[1]),
                MainActivity.money(choices[2]), MainActivity.money(choices[3])};
        int now = 0;
        for (int i = 0; i < choices.length; i++) if (choices[i] == bottleOverride) now = i;
        host.addView(segments(names, now, new Picked() {
            @Override public void picked(int i) {
                bottleOverride = choices[i];
                fillRows();
            }
        }), full(4));

        rows = new LinearLayout(context);
        rows.setOrientation(LinearLayout.VERTICAL);
        host.addView(rows, full(4)); // filled by updateLabels below

        Button add = button(false);
        add.setText(R.string.c_own_add);
        // One line in every language: long words shrink a little instead of wrapping.
        add.setMaxLines(1);
        add.setAutoSizeTextTypeUniformWithConfiguration(9, 15, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        add.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                showForm();
            }
        });
        host.addView(add, full(2));

        Button help = button(false);
        MainActivity.withIcon(context, help, R.drawable.ic_b_help, context.getString(R.string.c_help));
        help.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                showHelp();
            }
        });
        host.addView(help, full(14));

        TextView code = dim(R.string.c_barcode_hint);
        code.setPadding(0, dp(12), 0, dp(4));
        host.addView(code);
        updateLabels();
    }

    private void setCrate(int cents) {
        boolean valid = cents >= 0 && cents <= MAX_CENTS;
        if (valid == crateValid && (!valid || cents == crateCents)) return; // "1" and "1," are the same
        crateValid = valid;
        if (valid && cents != crateCents) {
            crateCents = cents;
            store.write(CRATE_FILE, String.valueOf(cents));
        }
        updateLabels();
    }

    private void updateLabels() {
        if (emptyButton == null) return;
        emptyButton.setEnabled(crateValid && crateCents > 0);
        if (emptyHint != null) emptyHint.setAlpha(crateValid && crateCents > 0 ? 1f : 0.5f); // greyed with the button (F-020)
        emptyButton.setText(crateValid ? context.getString(R.string.c_empty, MainActivity.money(crateCents))
                : context.getString(R.string.c_value_invalid));
        fillRows();
    }

    /**
     * One row per pack: what goes in and what it is worth, counted with one tap. The pinned crates
     * and the one used last come first (FEAT-010); the star pins or unpins.
     */
    private void fillRows() {
        if (rows == null) return;
        rows.removeAllViews();
        List<Pack> all = presets();
        all.addAll(own);
        List<String> keys = new ArrayList<String>();
        for (Pack p : all) keys.add(p.key);
        int[] head = {0};
        List<String> ordered = favs.order(keys, head);
        if (head[0] > 0 && head[0] < ordered.size()) rows.addView(dim(R.string.c_fav), full(4));
        int shown = 0;
        for (String key : ordered) {
            if (shown == head[0] && head[0] > 0 && head[0] < ordered.size()) rows.addView(dim(R.string.c_all), full(4));
            shown++;
            Pack found = null;
            for (Pack q : all) if (q.key.equals(key)) found = q;
            final Pack p = found;
            final int bottle = bottleOverride > 0 ? bottleOverride : p.bottleCents;
            final int crate = p.own() ? p.crateCents : crateCents;
            LinearLayout line = new LinearLayout(context);
            line.setOrientation(LinearLayout.HORIZONTAL);
            line.setGravity(Gravity.CENTER_VERTICAL);
            Button b = button(false);
            b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            // A pack is a row to tap, not a word: as round as the other rows.
            ((MaterialButton) b).setCornerRadius(dp(16));
            String sum = p.bottles + " × " + MainActivity.money(bottle)
                    + (crate > 0 ? " + " + MainActivity.money(crate) : "")
                    + " = " + MainActivity.money(p.bottles * bottle + Math.max(0, crate));
            b.setText(p.label() + "\n" + sum);
            b.setEnabled(p.own() || crateValid);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (counted) return;
                    counted = true;
                    if (!p.key.equals(favs.last)) {
                        favs.used(p.key);
                        saveFavourites();
                    }
                    listener.onFullCrate(p, bottle, crate);
                }
            });
            line.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            final boolean pinned = favs.pinned(p.key);
            MaterialButton star = button(false);
            star.setText(pinned ? "★" : "☆");
            star.setMinWidth(0);
            star.setMinimumWidth(0);
            star.setPadding(dp(14), dp(12), dp(14), dp(12));
            star.setMinimumHeight(dp(48));
            star.setContentDescription(context.getString(pinned ? R.string.c_unpin_fmt : R.string.c_pin_fmt, p.label()));
            star.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    favs.togglePin(p.key);
                    saveFavourites();
                    fillRows();
                }
            });
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sp.setMarginStart(dp(6));
            line.addView(star, sp);
            if (p.own()) {
                final MaterialButton remove = button(false);
                remove.setText("✕");
                remove.setMinWidth(0);
                remove.setMinimumWidth(0);
                remove.setContentDescription(context.getString(R.string.c_own_delete) + ": " + p.name);
                remove.setOnClickListener(new View.OnClickListener() {
                    // First tap asks, second tap deletes: no window over the window.
                    @Override public void onClick(View v) {
                        long now = SystemClock.uptimeMillis();
                        if (remove.getTag() == null) {
                            remove.setTag(now);
                            remove.setText(R.string.c_own_delete);
                            remove.setBackgroundTintList(ColorStateList.valueOf(context.getColor(R.color.bad_dim)));
                            remove.setTextColor(context.getColor(R.color.text));
                        } else if (now - (Long) remove.getTag() >= DOUBLE_TAP_MS) {
                            int at = own.indexOf(p);
                            own.remove(p);
                            // Deleted on purpose: a recovery from the backup must not bring it back (F-029).
                            if (!store.saveDeletion(PACKS_FILE, CrateSheet.this::saveOwn)) {
                                own.add(at, p); // still in the file: shown until it can be deleted
                                fillRows();
                                return;
                            }
                            if (favs.pinned(p.key) || p.key.equals(favs.last)) {
                                favs.forget(p.key);
                                saveFavourites();
                            }
                            fillRows();
                        }
                    }
                });
                LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rp.setMarginStart(dp(6));
                line.addView(remove, rp);
            }
            rows.addView(line, full(6));
        }
    }

    // --- own packs ----------------------------------------------------------

    void showForm() {
        newPage();
        host.addView(title(R.string.c_own_title));
        final EditText name = new TextInputEditText(context);
        name.setSingleLine(true);
        name.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        // Stops at the limit instead of refusing on "Save" with a message that does not name it (21.12.2026).
        name.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(MAX_NAME)});
        host.addView(MainActivity.boxed(context, name, R.string.c_own_name), full(6));
        final EditText count = new TextInputEditText(context);
        count.setInputType(InputType.TYPE_CLASS_NUMBER);
        host.addView(MainActivity.boxed(context, count, R.string.c_own_count), full(0));
        host.addView(small(R.string.c_bottle));
        final int[] bottlePick = {1};
        String[] names = new String[BOTTLE_VALUES.length];
        for (int i = 0; i < names.length; i++) names[i] = MainActivity.money(BOTTLE_VALUES[i]);
        host.addView(segments(names, bottlePick[0], new Picked() {
            @Override public void picked(int i) {
                bottlePick[0] = i;
            }
        }), full(4));
        host.addView(small(R.string.c_own_crate));
        final EditText crate = amountField();
        crate.setText(plain(crateCents));
        host.addView(MainActivity.boxed(context, crate, 0), full(0));
        final TextView problem = dim(R.string.c_own_invalid);
        problem.setTextColor(context.getColor(R.color.bad));
        problem.setVisibility(View.GONE);
        host.addView(problem);

        Button save = button(true);
        save.setText(R.string.save);
        final boolean[] saved = {false};
        save.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (saved[0]) return; // a second tap already on its way: one crate
                String n = name.getText().toString().trim();
                int bottles;
                try {
                    bottles = Integer.parseInt(count.getText().toString().trim());
                } catch (NumberFormatException e) {
                    bottles = 0;
                }
                int c = cents(crate.getText().toString());
                if (n.isEmpty() || n.length() > MAX_NAME || bottles < 1 || bottles > MAX_BOTTLES || c < 0 || c > MAX_CENTS) {
                    problem.setVisibility(View.VISIBLE);
                    return;
                }
                int bottle = BOTTLE_VALUES[bottlePick[0]];
                Pack added = new Pack("own" + System.currentTimeMillis(), n, bottles, 0, bottle, c);
                own.add(added);
                if (!saveOwn()) {   // the store has said why; the form stays, nothing typed is lost
                    own.remove(added);
                    return;
                }
                saved[0] = true;
                showMain();
            }
        });
        host.addView(save, full(10));
        host.addView(back());
    }

    /** The user's own packs; a damaged file is recovered from its backup (Store.load). */
    private void loadOwn() {
        List<Pack> stored = store.load(PACKS_FILE, CrateSheet::parseOwn);
        if (stored != null) own.addAll(stored);
    }

    /**
     * Store.Parser for packs.json. A pack the "Add" form would not have accepted is skipped, the
     * others load (17.11.2026: one broken pack used to cost every pack after it).
     */
    static List<Pack> parseOwn(String raw, Store.Skipped skipped) throws JSONException {
        List<Pack> packs = new ArrayList<Pack>();
        JSONArray arr = new JSONArray(raw);
        for (int i = 0; i < arr.length(); i++) {
            try {
                JSONObject o = arr.getJSONObject(i);
                String name = o.getString("name");
                int n = o.getInt("n"), b = o.getInt("b"), c = o.getInt("c");
                if (name.trim().isEmpty() || n < 1 || n > MAX_BOTTLES || b < 0 || b > MAX_CENTS || c < 0 || c > MAX_CENTS
                        || o.getDouble("n") != n || o.getDouble("b") != b || o.getDouble("c") != c) {
                    throw new JSONException("out of range: " + o);
                }
                packs.add(new Pack(o.getString("key"), name, n, 0, b, c));
            } catch (JSONException | RuntimeException e) {
                skipped.entry();
            }
        }
        return packs;
    }

    private boolean saveOwn() {
        JSONArray arr = new JSONArray();
        try {
            for (Pack p : own) {
                JSONObject o = new JSONObject();
                o.put("key", p.key);
                o.put("name", p.name);
                o.put("n", p.bottles);
                o.put("b", p.bottleCents);
                o.put("c", p.crateCents);
                arr.put(o);
            }
        } catch (JSONException e) {
            Log.w(Store.TAG, Store.failure("cannot build packs.json", e));
            return false;
        }
        return store.write(PACKS_FILE, arr.toString());
    }

    // --- help me decide -------------------------------------------------------

    /**
     * What can honestly be said: a crate carries no mark that tells its deposit, so the one
     * question is whether it splits in two. Then what the sources say about the bottles in it.
     */
    void showHelp() {
        newPage();
        host.addView(title(R.string.c_h_title));
        host.addView(dim(R.string.c_h_intro));
        TextView q = title(R.string.c_h_q);
        q.setPadding(0, dp(12), 0, dp(6));
        host.addView(q);
        host.addView(option(R.string.c_h_one, R.string.c_h_one_d, DepositRules.CRATE, R.string.c_h_one_why));
        host.addView(option(R.string.c_h_split, R.string.c_h_split_d, DepositRules.HALF_CRATE, R.string.c_h_split_why));
        host.addView(card(R.drawable.ic_g_logo, R.string.c_h_single_t, R.string.c_h_single));
        host.addView(card(R.drawable.ic_g_crate, R.string.c_h_broken_t, R.string.c_h_broken));
        TextView source = dim(R.string.c_h_source);
        source.setTextColor(context.getColor(R.color.accent));
        source.setPadding(0, dp(4), 0, 0);
        host.addView(source);
        host.addView(back());
    }

    private View option(int label, int detail, final int cents, final int why) {
        LinearLayout row = card(R.drawable.ic_g_crate, label, detail);
        row.setClickable(true);
        row.setContentDescription(context.getString(label) + ". " + context.getString(detail));
        row.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                showAnswer(cents, why);
            }
        });
        return row;
    }

    private void showAnswer(final int cents, int why) {
        newPage();
        TextView amount = new TextView(context);
        amount.setText(MainActivity.money(cents));
        amount.setTextSize(40);
        amount.setTypeface(Typeface.DEFAULT_BOLD);
        amount.setTextColor(context.getColor(R.color.accent));
        host.addView(amount);
        TextView reason = text(why, 14, R.color.text);
        reason.setPadding(0, dp(6), 0, dp(14));
        host.addView(reason);
        Button use = button(true);
        use.setText(context.getString(R.string.c_h_use, MainActivity.money(cents)));
        use.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                setCrate(cents);
                showMain();
            }
        });
        host.addView(use, full(0));
        TextView note = dim(R.string.c_h_note);
        note.setPadding(0, dp(10), 0, 0);
        host.addView(note);
        TextView back = text(R.string.g_back, 14, R.color.text_dim);
        MainActivity.speakPlain(back);
        back.setPadding(0, dp(14), 0, dp(4));
        back.setMinHeight(dp(48)); // Keep the whole target reachable even with small text (C-030).
        back.setFocusable(true);
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                showHelp();
            }
        });
        host.addView(back);
    }

    // --- small helpers --------------------------------------------------------

    private interface Picked {
        void picked(int index);
    }

    /**
     * A row of equal buttons of which one is picked (it gets the ring). Radio buttons side by
     * side broke into several lines in long languages; these shrink their words instead.
     */
    private LinearLayout segments(String[] names, int picked, final Picked listener) {
        final LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        // Shrunk words sit lower on their baseline; aligned by it, a button slid out of the row.
        row.setBaselineAligned(false);
        for (int i = 0; i < names.length; i++) {
            final int index = i;
            MaterialButton b = button(false);
            b.setText(names[i]);
            b.setMaxLines(1);
            b.setInsetTop(0);
            b.setInsetBottom(0);
            b.setMinWidth(0);
            b.setMinimumWidth(0);
            // The platform's own method (Android 8+): AppCompat's is for its library only (lint RestrictedApi).
            ((TextView) b).setAutoSizeTextTypeUniformWithConfiguration(9, 15, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
            b.setPadding(dp(4), dp(10), dp(4), dp(10));
            // A word gets more room than an amount such as "0,25€".
            float weight = names[i].length() > 6 ? 1.7f : 1f;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight);
            lp.setMarginEnd(i < names.length - 1 ? dp(4) : 0);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    mark(row, index);
                    listener.picked(index);
                }
            });
            row.addView(b, lp);
        }
        mark(row, picked);
        return row;
    }

    private void mark(LinearLayout row, int picked) {
        for (int i = 0; i < row.getChildCount(); i++) {
            MaterialButton b = (MaterialButton) row.getChildAt(i);
            // The picked one gets the accent ring, as before.
            b.setStrokeColor(ColorStateList.valueOf(context.getColor(R.color.accent)));
            b.setStrokeWidth(i == picked ? dp(2) : 0);
            b.setTypeface(i == picked ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            b.setSelected(i == picked);
        }
    }

    /** "1,50" → 150; "" or nonsense → -1. Comma or point, up to two decimals. */
    static int cents(String typed) {
        if (typed == null) return -1;
        // Parse decimal digits in any script, including pasted amounts with an Arabic separator (C-031).
        StringBuilder digits = new StringBuilder(typed.length());
        for (int i = 0; i < typed.length();) {
            int cp = typed.codePointAt(i);
            i += Character.charCount(cp);
            int digit = Character.digit(cp, 10);
            digits.appendCodePoint(digit >= 0 ? '0' + digit : cp);
        }
        String t = digits.toString().replaceAll("[€\\p{Z}]", " ").trim().replace(',', '.').replace('٫', '.');
        if (!t.matches("\\d{1,3}(\\.\\d{0,2})?")) return -1;
        return (int) Math.round(Double.parseDouble(t.endsWith(".") ? t + "0" : t) * 100);
    }

    private static String plain(int cents) {
        return String.format(Locale.GERMANY, "%.2f", cents / 100.0);
    }

    private EditText amountField() {
        EditText e = new TextInputEditText(context);
        e.setSingleLine(true);
        // Ask for a decimal keyboard without filtering out non-Latin digits before validation (C-031).
        e.setRawInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        return e;
    }

    private View back() {
        TextView back = text(R.string.g_back, 14, R.color.text_dim);
        MainActivity.speakPlain(back);
        back.setPadding(0, dp(14), 0, dp(4));
        back.setMinHeight(dp(48)); // Keep the whole target reachable even with small text (C-030).
        back.setFocusable(true);
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                showMain();
            }
        });
        return back;
    }

    private LinearLayout card(int icon, int label, int detail) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundResource(R.drawable.choice);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        row.setLayoutParams(full(6));
        ImageView pic = new ImageView(context);
        pic.setImageResource(icon);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(40), dp(40));
        ip.setMarginEnd(dp(12));
        row.addView(pic, ip);
        LinearLayout words = new LinearLayout(context);
        words.setOrientation(LinearLayout.VERTICAL);
        TextView t = text(label, 15, R.color.text);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        words.addView(t);
        words.addView(text(detail, 12, R.color.text_dim));
        row.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return row;
    }

    /** A Material button; filled for the page's main action, tonal otherwise. */
    private MaterialButton button(boolean filled) {
        MaterialButton b = MainActivity.dialogButton(context, filled);
        b.setPadding(dp(12), dp(10), dp(12), dp(10));
        return b;
    }

    private RadioButton radio(String label) {
        RadioButton b = new MaterialRadioButton(context);
        b.setId(View.generateViewId());
        b.setText(label);
        b.setTextColor(context.getColor(R.color.text));
        return b;
    }

    private TextView heading(int res) {
        TextView t = text(res, 14, R.color.accent);
        t.setPadding(0, dp(10), 0, dp(2));
        return t;
    }

    private TextView title(int res) {
        TextView t = text(res, 17, R.color.text);
        t.setPadding(0, 0, 0, dp(4));
        return t;
    }

    private TextView small(int res) {
        TextView t = text(res, 13, R.color.text);
        t.setPadding(0, dp(6), 0, 0);
        return t;
    }

    private TextView dim(int res) {
        return text(res, 13, R.color.text_dim);
    }

    private TextView text(int res, int sp, int color) {
        TextView t = new TextView(context);
        t.setText(res);
        t.setTextSize(sp);
        t.setTextColor(context.getColor(color));
        return t;
    }

    private LinearLayout.LayoutParams full(int bottomDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(bottomDp);
        return lp;
    }

    private int dp(int v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }
}
