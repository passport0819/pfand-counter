package app.pfandcounter;

import android.content.Context;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.textfield.TextInputEditText;

/**
 * The quick quantity picker behind a long press on +0,08€ / +0,15€ / +0,25€ (FEAT-009,
 * 25.11.2026): +2, +4, +6, +10 or a typed whole number from 1 to 99, counted in one step. The
 * window is filled like CrateSheet's, so the page check can measure it.
 */
final class QuickQuantity {

    interface Listener {
        void onQuantity(int quantity);
    }

    private final Context context;
    private final LinearLayout host;
    private final Listener listener;

    QuickQuantity(Context context, LinearLayout host, Listener listener) {
        this.context = context;
        this.host = host;
        this.listener = listener;
    }

    /** `sampleError`: page check only, shows the error line under the typed field. */
    void show(boolean sampleError) {
        host.removeAllViews();
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        final boolean[] fast = {false}; // two quick taps on a preset count once (review 25.11.2026)
        for (int i = 0; i < FastCount.QUICK.length; i++) {
            final int n = FastCount.QUICK[i];
            MaterialButton b = MainActivity.dialogButton(context, false);
            b.setText("+" + n);
            b.setMaxLines(1);
            b.setMinWidth(0);
            b.setMinimumWidth(0);
            b.setContentDescription(context.getString(R.string.q_plus_fmt, n));
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (fast[0]) return;
                    fast[0] = true;
                    listener.onQuantity(n);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            if (i < FastCount.QUICK.length - 1) lp.setMarginEnd(dp(6));
            row.addView(b, lp);
        }
        host.addView(row, full(10));

        final EditText field = new TextInputEditText(context);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_NUMBER);
        field.setImeOptions(EditorInfo.IME_ACTION_DONE);
        host.addView(MainActivity.boxed(context, field, R.string.q_custom), full(4));
        final TextView problem = new TextView(context);
        problem.setText(R.string.q_invalid);
        problem.setTextSize(13);
        problem.setTextColor(context.getColor(R.color.bad));
        problem.setVisibility(sampleError ? View.VISIBLE : View.GONE);
        host.addView(problem, full(4));

        final MaterialButton add = MainActivity.dialogButton(context, true);
        add.setText(R.string.q_add);
        final boolean[] sent = {false};
        final Runnable send = new Runnable() {
            @Override public void run() {
                if (sent[0]) return; // Enter and a tap together count once
                int n = FastCount.quantity(field.getText().toString());
                if (n < 0) {
                    problem.setVisibility(View.VISIBLE);
                    return;
                }
                sent[0] = true;
                listener.onQuantity(n);
            }
        };
        add.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                send.run();
            }
        });
        field.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int actionId, android.view.KeyEvent event) {
                if (actionId != EditorInfo.IME_ACTION_DONE) return false;
                send.run();
                return true;
            }
        });
        host.addView(add, full(0));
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
