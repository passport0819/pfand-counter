package app.pfandcounter;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.LuminanceSource;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.Reader;
import com.google.zxing.ReaderException;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.datamatrix.DataMatrixReader;
import com.google.zxing.oned.MultiFormatUPCEANReader;
import com.google.zxing.qrcode.QRCodeReader;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;

/**
 * Barcode reading, kept free of Android types on purpose: the same class runs in the app and in
 * tools/DecodeTest.java on the computer, so the reading chain can be proven without a camera.
 *
 * Two readers, tried in order: the product barcodes (EAN, UPC) first, in both orientations, and
 * only then the square codes (QR, Data Matrix). A QR code reads at any angle, so trying it first
 * would win against the product barcode right next to it. The square codes are read at all so the
 * app can say "that is not the product barcode" instead of staying silent — and because the new
 * GS1 QR codes carry the product number too (ProductCode decides).
 *
 * ZXing's readers for exactly these codes, called directly: MultiFormatReader picks them at run
 * time, so all of its readers were in the app, also those for codes that are never asked for.
 */
class Decoder {

    private static final Map<DecodeHintType, Object> PRODUCT_HINTS = hints(
            BarcodeFormat.EAN_13, BarcodeFormat.EAN_8, BarcodeFormat.UPC_A, BarcodeFormat.UPC_E);
    private static final Map<DecodeHintType, Object> SQUARE_HINTS = hints(
            BarcodeFormat.QR_CODE, BarcodeFormat.DATA_MATRIX);

    private final Reader[] products = {new MultiFormatUPCEANReader(PRODUCT_HINTS)};
    private final Reader[] squares = {new QRCodeReader(), new DataMatrixReader()};

    private static Map<DecodeHintType, Object> hints(BarcodeFormat... formats) {
        Map<DecodeHintType, Object> hints = new EnumMap<DecodeHintType, Object>(DecodeHintType.class);
        hints.put(DecodeHintType.POSSIBLE_FORMATS, Arrays.asList(formats));
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        return hints;
    }

    /** How the last product barcode lay in the frame; the next one mostly lies the same way. */
    private boolean sideways = true;

    /**
     * One camera frame as the sensor delivers it. Returns null when it holds no readable code,
     * which is the normal outcome.
     */
    Result readFrame(byte[] plane, int rowStride, int width, int height) {
        // A bottle held upright in a portrait phone lands sideways in the sensor buffer, and
        // one-dimensional codes are only read along rows: along the buffer's own and across them.
        Result found = readProduct(plane, rowStride, width, height, sideways);
        if (found == null) {
            found = readProduct(plane, rowStride, width, height, !sideways);
            if (found != null) sideways = !sideways;
        }
        return found != null ? found : read(squares, plane, rowStride, height, width, height);
    }

    private Result readProduct(byte[] plane, int rowStride, int width, int height, boolean across) {
        return across ? read(products, new Turned(plane, rowStride, width, height))
                : read(products, plane, rowStride, height, width, height);
    }

    /**
     * One attempt on a grey-scale plane, in one orientation: the product number, or null — both
     * for "nothing readable" and for a code that is not a product number.
     */
    String decode(byte[] data, int dataWidth, int dataHeight, int cropWidth, int cropHeight) {
        Result found = read(products, data, dataWidth, dataHeight, cropWidth, cropHeight);
        if (found == null) found = read(squares, data, dataWidth, dataHeight, cropWidth, cropHeight);
        return found == null ? null : ProductCode.of(found.getBarcodeFormat(), found.getText());
    }

    private Result read(Reader[] readers, byte[] data, int dataWidth, int dataHeight,
                        int cropWidth, int cropHeight) {
        return read(readers, new PlanarYUVLuminanceSource(
                data, dataWidth, dataHeight, 0, 0, cropWidth, cropHeight, false));
    }

    /** The first of `readers` that finds a code; both square ones look at the same black and white picture. */
    private Result read(Reader[] readers, LuminanceSource source) {
        BinaryBitmap image = new BinaryBitmap(new HybridBinarizer(source));
        for (Reader reader : readers) {
            try {
                Result result = reader.decode(image, readers == products ? PRODUCT_HINTS : SQUARE_HINTS);
                String text = result.getText();
                return text == null || text.isEmpty() ? null : result;
            } catch (ReaderException e) {
                // no such code in it: the next reader
            } catch (Exception e) {
                return null;
            } finally {
                reader.reset();
            }
        }
        return null;
    }

    /**
     * A plane of width x height read a quarter turn clockwise, each row fetched when the reader asks
     * for it: it looks at every fifth or sixth and stops at the first that reads, while turning the
     * whole picture first took longer than reading it (25.12.2026).
     */
    static final class Turned extends LuminanceSource {
        private final byte[] plane;
        private final int rowStride;

        Turned(byte[] plane, int rowStride, int width, int height) {
            super(height, width);
            this.plane = plane;
            this.rowStride = rowStride;
        }

        @Override public byte[] getRow(int y, byte[] row) {
            int length = getWidth();
            if (row == null || row.length < length) row = new byte[length];
            int from = (length - 1) * rowStride + y;
            for (int x = 0; x < length; x++, from -= rowStride) row[x] = plane[from];
            return row;
        }

        /** The whole picture; the readers of one-dimensional codes never ask for it. */
        @Override public byte[] getMatrix() {
            byte[] all = new byte[getWidth() * getHeight()];
            rotate90(plane, rowStride, getHeight(), getWidth(), all);
            return all;
        }
    }

    /**
     * Rows of rowStride bytes that hold width pixels each: moves them together in place, so a row is
     * width bytes long. The reader of the square codes otherwise copies every frame to do that.
     */
    static void closeUp(byte[] plane, int rowStride, int width, int height) {
        if (rowStride == width) return;
        for (int y = 1; y < height; y++) System.arraycopy(plane, y * rowStride, plane, y * width, width);
    }

    /**
     * Turns a grey-scale plane a quarter turn clockwise into {@code out}, which must hold
     * width*height bytes and is then read as (height x width).
     */
    static void rotate90(byte[] src, int srcStride, int width, int height, byte[] out) {
        for (int y = 0; y < height; y++) {
            int srcRow = y * srcStride;
            int dstCol = height - 1 - y;
            for (int x = 0; x < width; x++) {
                out[x * height + dstCol] = src[srcRow + x];
            }
        }
    }
}
