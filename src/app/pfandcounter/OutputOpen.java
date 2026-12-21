package app.pfandcounter;

import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;

/**
 * Opens a file the user picked for writing. "wt" cuts an existing file to the new length (with
 * "w" some providers keep the old tail from Android 10 on, F-001 of 26.11.2026). Some cloud
 * folders refuse "wt"; only then "w" is tried (release review 28.11.2026, F-002), and the file is
 * cut to nothing before writing, so a shorter export leaves no old tail (CodeRabbit 28.11.2026).
 * Other errors (no space, permission withdrawn) are not retried: they come out as they are.
 */
final class OutputOpen {
    private OutputOpen() { }

    /** One way of opening the picked file in a mode, such as ContentResolver.openOutputStream(uri, mode). */
    interface Opener {
        OutputStream open(String mode) throws IOException;
    }

    interface Writer {
        void write(OutputStream out) throws IOException, org.json.JSONException;
    }

    // Some providers report a failed export only on close (C-002).
    static void write(Opener opener, Writer writer) throws IOException, org.json.JSONException {
        try (OutputStream out = open(opener)) {
            writer.write(out);
        }
    }

    static OutputStream open(Opener opener) throws IOException {
        OutputStream out = null;
        try {
            out = opener.open("wt");
        } catch (FileNotFoundException | IllegalArgumentException | UnsupportedOperationException refused) {
            // the provider does not know "wt": "w" below
        }
        if (out == null) {
            out = opener.open("w");
            // openOutputStream may return null (provider crashed); OutputOpenTest case 8 covers it
            if (out == null) throw new IOException("no stream"); // NOSONAR java:S2583 false positive
            try {
                cut(out);
            } catch (IOException e) {
                out.close();
                throw e;
            }
        }
        return out;
    }

    /**
     * Cuts a file opened with "w" to nothing. A pipe has no position: the provider takes what comes
     * through it as the whole new file, so there is no old content to remove. Any other failure to
     * cut is an error, not a file with an old tail (CodeRabbit 28.11.2026).
     */
    private static void cut(OutputStream out) throws IOException {
        if (!(out instanceof FileOutputStream)) return;
        java.nio.channels.FileChannel channel = ((FileOutputStream) out).getChannel();
        try {
            channel.position();
        } catch (IOException notSeekable) {
            return; // a pipe
        }
        channel.truncate(0);
    }
}
