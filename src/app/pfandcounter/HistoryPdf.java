package app.pfandcounter;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.pdf.PdfDocument;

import java.io.IOException;
import java.io.OutputStream;
import java.util.List;

/**
 * The return history as a PDF (FEAT-006, 26.11.2026), drawn with the system's PdfDocument: A4
 * pages, a title and the date range on the first, a table of date, total, items and crates, and a
 * sum line after the last row. No library.
 */
final class HistoryPdf {
    private HistoryPdf() {}

    private static final int W = 595, H = 842, MARGIN = 48, ROW = 20;

    /** Texts the caller translated; `rows` oldest first, `range` e.g. "2026-01-03 - 2026-11-25". */
    static void write(OutputStream out, String title, String range, String colDate, String colTotal,
            String colItems, String colCrates, String sumLabel, List<String[]> rows, String[] sum)
            throws IOException {
        PdfDocument doc = new PdfDocument();
        try {
            Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
            text.setTextSize(11);
            Paint bold = new Paint(text);
            bold.setTypeface(Typeface.DEFAULT_BOLD);
            Paint big = new Paint(bold);
            big.setTextSize(18);
            // Columns: date left, the three numbers right-aligned.
            int[] right = {0, 300, 410, W - MARGIN};
            int pageNo = 0;
            int i = 0;
            boolean sumDone = false;
            while (!sumDone) {
                PdfDocument.Page page = doc.startPage(new PdfDocument.PageInfo.Builder(W, H, ++pageNo).create());
                Canvas c = page.getCanvas();
                int y = MARGIN;
                if (pageNo == 1) {
                    c.drawText(title, MARGIN, y + 14, big);
                    y += 34;
                    c.drawText(range, MARGIN, y, text);
                    y += 28;
                }
                y = line(c, bold, y, right, colDate, colTotal, colItems, colCrates);
                while (i < rows.size() && y < H - MARGIN - ROW) {
                    String[] r = rows.get(i++);
                    y = line(c, text, y, right, r[0], r[1], r[2], r[3]);
                }
                // The sum needs 6 pt and a row; else it goes on a page of its own (review 26.11., F-004).
                if (i >= rows.size() && y + 6 + ROW <= H - MARGIN) {
                    y += 6;
                    c.drawLine(MARGIN, y + 4, W - MARGIN, y + 4, bold);
                    line(c, bold, y, right, sumLabel, sum[0], sum[1], sum[2]);
                    sumDone = true;
                }
                doc.finishPage(page);
            }
            doc.writeTo(out);
        } finally {
            doc.close();
        }
    }

    private static int line(Canvas c, Paint p, int y, int[] right, String a, String b, String n, String k) {
        y += ROW;
        c.drawText(a, MARGIN, y, p);
        p.setTextAlign(Paint.Align.RIGHT);
        c.drawText(b, right[1], y, p);
        c.drawText(n, right[2], y, p);
        c.drawText(k, right[3], y, p);
        p.setTextAlign(Paint.Align.LEFT);
        return y;
    }
}
