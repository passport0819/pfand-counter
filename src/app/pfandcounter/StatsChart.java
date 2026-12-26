package app.pfandcounter;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/**
 * A plain column chart drawn on the canvas, no library: one column per label, its value written
 * above it, the label below. Used for the amount counted per month.
 */
class StatsChart extends View {
    private final String[] labels;
    private final long[] values;
    private final String[] shown;
    private final Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;

    StatsChart(Context ctx, String[] labels, long[] values, String[] shown) {
        super(ctx);
        this.labels = labels;
        this.values = values;
        this.shown = shown;
        density = ctx.getResources().getDisplayMetrics().density;
        bar.setColor(ctx.getColor(R.color.accent));
        track.setColor(ctx.getColor(R.color.surface_high));
        text.setColor(ctx.getColor(R.color.text_dim));
        text.setTextAlign(Paint.Align.CENTER);
        // scaledDensity is deprecated since Android 14; this follows the font size the same way (F-024).
        text.setTextSize(android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 11,
                ctx.getResources().getDisplayMetrics()));
        setContentDescription(description(labels, values));
    }

    // Only the compact chart may round, and never a positive amount below one euro (C-028).
    static String label(long cents) {
        if (cents > 0 && cents < 100) return exact(cents);
        return (cents / 100 + (cents % 100 >= 50 ? 1 : 0)) + "€";
    }

    static String exact(long cents) {
        return java.math.BigDecimal.valueOf(cents, 2).toPlainString().replace('.', ',') + "€";
    }

    static String description(String[] labels, long[] values) {
        StringBuilder said = new StringBuilder();
        for (int i = 0; i < labels.length; i++) said.append(labels[i]).append(": ").append(exact(values[i])).append(". ");
        return said.toString();
    }

    @Override protected void onMeasure(int w, int h) {
        setMeasuredDimension(MeasureSpec.getSize(w), Math.round(150 * density + 2 * text.getTextSize()));
    }

    @Override protected void onDraw(Canvas c) {
        int n = labels.length;
        if (n == 0) return;
        long max = 1;
        for (long v : values) max = Math.max(max, v);
        float line = text.getTextSize() * 1.3f;
        float top = line, bottom = getHeight() - line;
        float slot = getWidth() / (float) n;
        float width = Math.min(slot * 0.6f, 36 * density);
        float radius = 4 * density;
        for (int i = 0; i < n; i++) {
            // Left to right in both reading directions: time runs from old to new.
            float mid = slot * i + slot / 2;
            RectF full = new RectF(mid - width / 2, top + line, mid + width / 2, bottom);
            c.drawRoundRect(full, radius, radius, track);
            float h = (full.height()) * values[i] / max;
            // A small amount still gets a bar of two corners; its value goes above that, not into it (F-024).
            float drawn = values[i] > 0 ? Math.max(h, 2 * radius) : h;
            if (values[i] > 0) {
                c.drawRoundRect(new RectF(full.left, bottom - drawn, full.right, bottom), radius, radius, bar);
            }
            // Leave room between adjacent amounts at large font sizes (C-028), and between the months.
            within(c, shown[i], mid, bottom - drawn - line * 0.3f, slot * 0.95f);
            within(c, labels[i], mid, getHeight() - text.descent(), slot * 0.95f);
        }
    }

    /** Draws `words` centred on `x`, narrowed only where they are wider than `room`. */
    private void within(Canvas c, String words, float x, float y, float room) {
        float length = text.measureText(words);
        if (length > room) text.setTextScaleX(room / length);
        c.drawText(words, x, y, text);
        text.setTextScaleX(1);
    }
}
