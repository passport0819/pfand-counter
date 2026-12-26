package app.pfandcounter;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;

/**
 * Plain files in the app's private directory. No database, nothing to migrate.
 *
 * Every write keeps the file it replaces as "<name>.bak". A JSON file that cannot be read or
 * parsed is moved aside as "<name>.damaged" (so no later save overwrites it) and the backup is
 * used instead (17.11.2026, after a broken current.json was silently replaced by an empty list).
 */
class Store {
    static final String TAG = "PfandCounter";
    static final String BACKUP = ".bak";
    static final String DAMAGED = ".damaged";
    /**
     * No file of this app comes near this: the largest, rules.json, holds about 60 bytes per learned
     * barcode, and even DepositRules.MAX_LEARNED of them with the longest names (200 characters of
     * 3 bytes each) stay under 6.5 MB (BackupTest, 28.11.2026). Anything bigger is damage, and
     * reading it whole could run out of memory at every start (17.11.2026). Nothing bigger is
     * written either, so no file is saved that the next start would refuse.
     */
    static final long MAX_BYTES = 8L * 1024 * 1024;
    /**
     * One lock for every Store, also two on the same folder: two writes of one file at once could
     * otherwise interleave their .tmp and .bak steps (19.11.2026, F-018). Writes are small and rare.
     */
    private static final Object LOCK = new Object();

    /** Turns a file's text into its content; throws for text that is not what was saved. */
    interface Parser<T> {
        T parse(String raw, Skipped skipped) throws Exception;
    }

    /**
     * Entries a parser had to leave out of an otherwise readable file. The others load; the file
     * is copied aside as evidence, since the next save writes it without them.
     */
    static final class Skipped {
        private final String file;
        int count;

        Skipped(String file) {
            this.file = file;
        }

        /** The content comes from the ".bak", so the file itself may be missing. */
        boolean fromBackup() {
            return file.endsWith(BACKUP);
        }

        // Count only. Even a parser error can quote a barcode or a whole file (C-017).
        void entry() {
            count++;
        }

        String summary() {
            return file + ": invalid entries skipped: " + count;
        }
    }

    /** No message, cause or stack trace from a file or document provider (C-017). */
    static String failure(String operation, Throwable error) {
        return operation + ": " + error.getClass().getSimpleName();
    }

    private final File dir;
    private Runnable onWriteFailed;

    Store(Context ctx) {
        dir = ctx.getFilesDir();
    }

    /** Files in `dir` instead, e.g. Context.getNoBackupFilesDir() for what must stay on this phone. */
    Store(File dir) {
        this.dir = dir;
    }

    /** Called on the writing thread after every write that did not reach the disk. */
    void setOnWriteFailed(Runnable r) {
        onWriteFailed = r;
    }

    /** The text of `name`, or null when it is missing or cannot be read (both logged as such). */
    String read(String name) {
        try {
            return readOrThrow(name);
        } catch (IOException e) {
            Log.w(TAG, failure("cannot read " + name, e));
            return null;
        }
    }

    // A missing switch is off. On damage, block lookups and avoid keeping new history (C-003).
    boolean switchOn(String name, boolean onDamage) {
        try {
            if (Files.notExists(new File(dir, name).toPath())) return false;
            String value = readOrThrow(name);
            if (value != null && "0".equals(value.trim())) return false;
            if (value != null && "1".equals(value.trim())) return true;
        } catch (IOException | SecurityException ignored) {
            // The safer default below also covers malformed settings.
        }
        return onDamage;
    }

    // Deletions must survive recovery without destroying the fallback on a failed write (C-006).
    boolean saveDeletion(String name, java.util.function.BooleanSupplier save) {
        synchronized (LOCK) {
            if (!save.getAsBoolean()) return false;
            dropBackup(name);
            return true;
        }
    }

    /** Everything in the file deleted: copies kept aside from a damaged one hold the same data and go too. */
    boolean saveAllDeleted(String name, java.util.function.BooleanSupplier save) {
        synchronized (LOCK) {
            if (!saveDeletion(name, save)) return false;
            for (int i = 1; i < 100; i++) {
                File f = new File(dir, name + DAMAGED + (i == 1 ? "" : "." + i));
                if (f.exists() && !f.delete()) Log.w(TAG, "cannot delete " + f.getName());
            }
            return true;
        }
    }

    // For additions the list goes first. Reverse for a decrease so a crash can only undercount (C-007).
    static boolean saveCount(long before, long after, java.util.function.BooleanSupplier list,
                             java.util.function.BooleanSupplier numbers) {
        return after < before ? numbers.getAsBoolean() && list.getAsBoolean()
                : list.getAsBoolean() && numbers.getAsBoolean();
    }

    // Do not discard the only copy when either half of reset or undo fails (C-001).
    boolean replaceList(java.util.function.BooleanSupplier saveFirst, Runnable afterSave) {
        if (!saveFirst.getAsBoolean()) return false;
        afterSave.run();
        return true;
    }

    /** Null only for a missing file; a file that is there but unreadable or oversized throws. */
    private String readOrThrow(String name) throws IOException {
        File f = new File(dir, name);
        if (!f.exists()) return null;
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(f, "r");
            long size = raf.length();
            if (size > MAX_BYTES) throw new IOException(name + " is " + size + " bytes, over " + MAX_BYTES);
            byte[] buf = new byte[(int) size];
            raf.readFully(buf);
            return new String(buf, StandardCharsets.UTF_8);
        } finally {
            if (raf != null) try { raf.close(); } catch (IOException ignored) { }
        }
    }

    /**
     * The content of `name`, or null when there is none. Unreadable or not what `parser` accepts:
     * the file is moved to "<name>.damaged" and "<name>.bak" is tried; null only when that fails
     * too. Missing with an intact "<name>.bak": the backup (19.11.2026, F-018: a failed copy back
     * after an earlier recovery left only the .bak, and the next start began empty; since 25.12.2026
     * also an end between the two renames of a write, see backUp). Every delete
     * on purpose takes the .bak along (delete, dropBackup), so nothing deleted comes back. Every
     * JSON file goes through here, so all get the same recovery.
     */
    <T> T load(String name, Parser<T> parser) {
        synchronized (LOCK) {
            return loadLocked(name, parser);
        }
    }

    private <T> T loadLocked(String name, Parser<T> parser) {
        String raw;
        boolean missing = false;
        try {
            raw = readOrThrow(name);
            if (raw == null) {
                if (!new File(dir, name + BACKUP).exists()) return null;
                missing = true;
                Log.w(TAG, name + " missing, trying " + name + BACKUP);
            }
        } catch (IOException e) {
            Log.w(TAG, failure(name + " unreadable", e));
            raw = null;
        }
        if (raw != null) {
            Skipped skipped = new Skipped(name);
            try {
                T content = parser.parse(raw, skipped);
                if (skipped.count > 0) {
                    Log.w(TAG, skipped.summary());
                    keepCopy(name);
                }
                return content;
            } catch (Exception | StackOverflowError e) { // nested too deep: damaged like any other
                Log.w(TAG, failure(name + " invalid", e));
            }
        }
        if (!missing) keepDamaged(name);
        String bak = name + BACKUP;
        try {
            String old = readOrThrow(bak);
            if (old == null) {
                Log.w(TAG, name + ": no backup, starting empty");
                return null;
            }
            Skipped skipped = new Skipped(bak);
            T content = parser.parse(old, skipped);
            if (skipped.count > 0) Log.w(TAG, skipped.summary());
            Log.w(TAG, name + ": loaded from " + bak);
            // Back under its own name, or the next start would find the file missing and start empty
            // (rules, stats and packs are saved only when they change; found by a review, 18.11.2026).
            // Via a synced temporary copy, so a crash midway cannot leave a half file under the name.
            File back = new File(dir, name + ".tmp");
            try {
                syncedCopy(new File(dir, bak), back);
                if (!back.renameTo(new File(dir, name))) throw new IOException("rename failed");
            } catch (IOException e) {
                Log.w(TAG, failure("cannot put " + bak + " back as " + name, e));
                if (back.exists() && !back.delete()) Log.w(TAG, "cannot delete " + back.getName());
            }
            return content;
        } catch (Exception | StackOverflowError e) {
            Log.w(TAG, failure(name + ": backup unusable too, starting empty", e));
            return null;
        }
    }

    /** Moves the damaged file out of the way of the next save, under a name not yet taken. */
    private void keepDamaged(String name) {
        File f = new File(dir, name);
        File to = evidenceFile(name);
        if (to == null || !f.renameTo(to)) Log.w(TAG, "cannot keep damaged " + name + " aside");
        else Log.w(TAG, name + " kept as " + to.getName());
    }

    /**
     * A readable file that lost entries: a copy as evidence, the file itself stays for this run.
     * Once only: a file saved rarely (rules.json) is loaded unchanged at every start.
     */
    private void keepCopy(String name) {
        File from = new File(dir, name);
        try {
            byte[] now = Files.readAllBytes(from.toPath());
            for (int i = 1; i < 100; i++) {
                File f = new File(dir, name + DAMAGED + (i == 1 ? "" : "." + i));
                if (f.exists() && f.length() == now.length
                        && Arrays.equals(now, Files.readAllBytes(f.toPath()))) return;
            }
            File to = evidenceFile(name);
            if (to == null) throw new IOException("no free name");
            Files.copy(from.toPath(), to.toPath());
            Log.w(TAG, name + " copied to " + to.getName() + " (entries skipped)");
        } catch (IOException e) {
            Log.w(TAG, failure("cannot keep a copy of " + name, e));
        }
    }

    /** "<name>.damaged", or ".damaged.2" … when earlier evidence is still there; it is never overwritten. */
    private File evidenceFile(String name) {
        for (int i = 1; i < 100; i++) {
            File f = new File(dir, name + DAMAGED + (i == 1 ? "" : "." + i));
            if (!f.exists()) return f;
        }
        return null;
    }

    /**
     * Writes via a temporary file so a crash mid-write cannot shred the data, and keeps the file it
     * replaces as "<name>.bak". False when the new content did not reach the disk; the file as it
     * was stays in place then. A ".json" name must be read with load(), see backUp().
     */
    boolean write(String name, String content) {
        synchronized (LOCK) {
            return writeLocked(name, content);
        }
    }

    private boolean writeLocked(String name, String content) {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) {
            // load() would take it for damage at the next start and fall back to the .bak: written,
            // it would lose this state and the one before (CodeRabbit on 1.3, finding 4).
            Log.w(TAG, "not writing " + name + ": " + bytes.length + " bytes, over " + MAX_BYTES);
            if (onWriteFailed != null) onWriteFailed.run();
            return false;
        }
        File tmp = new File(dir, name + ".tmp");
        File target = new File(dir, name);
        FileOutputStream out = null;
        boolean ok = false;
        try {
            out = new FileOutputStream(tmp);
            out.write(bytes);
            out.getFD().sync();
            out.close();
            out = null;
            boolean moved = target.exists() && backUp(name, target);
            ok = tmp.renameTo(target);
            if (!ok) {
                Log.w(TAG, "cannot rename " + tmp.getName() + " to " + name);
                if (moved && !new File(dir, name + BACKUP).renameTo(target)) Log.w(TAG, "cannot put back " + name);
            }
        } catch (IOException e) {
            Log.w(TAG, failure("cannot write " + name, e));
        } finally {
            if (out != null) try { out.close(); } catch (IOException ignored) { }
            if (!ok && tmp.exists() && !tmp.delete()) Log.w(TAG, "cannot delete " + tmp.getName());
        }
        if (!ok && onWriteFailed != null) onWriteFailed.run();
        return ok;
    }

    /**
     * `target`, about to be replaced, becomes "<name>.bak". A JSON file is moved there: its bytes
     * reached the disk when it was written itself, so nothing has to be copied and forced to the
     * disk again, which every scan waited for. A crash before the new file takes its place leaves
     * only the .bak, and load() goes on from there. The switches (.txt) are read without that
     * recovery and must never be missing: they are copied. True when `target` was moved.
     */
    private boolean backUp(String name, File target) {
        File bak = new File(dir, name + BACKUP);
        if (name.endsWith(".json") && target.isFile()) {
            if (target.renameTo(bak)) return true;
            Log.w(TAG, "cannot back up " + name);
            return false;
        }
        // Via a synced temporary copy and a rename (19.11.2026, F-018): a crash while copying left a
        // half .bak before, unusable on the day the file itself breaks.
        File bakTmp = new File(dir, name + BACKUP + ".tmp");
        try {
            syncedCopy(target, bakTmp);
            if (!bakTmp.renameTo(bak)) throw new IOException("rename failed");
        } catch (IOException e) {
            if (bakTmp.exists() && !bakTmp.delete()) Log.w(TAG, "cannot delete " + bakTmp.getName());
            // The new content still goes in: losing it would be worse than an older backup.
            Log.w(TAG, failure("cannot back up " + name, e));
        }
        return false;
    }

    /** `from` copied to `to` and forced to the disk before anyone renames it into place. */
    private static void syncedCopy(File from, File to) throws IOException {
        Files.copy(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING);
        try (FileChannel ch = FileChannel.open(to.toPath(), StandardOpenOption.WRITE)) {
            ch.force(true);
        }
    }

    /** Also while only the backup of a JSON file is there: load() goes on from it (see backUp). */
    boolean exists(String name) {
        return new File(dir, name).exists()
                || name.endsWith(".json") && new File(dir, name + BACKUP).exists();
    }

    /**
     * After the user cleared a file on purpose ("forget all learned", "reset statistics"): the copy of
     * the content before goes, so a later recovery cannot bring back what was cleared.
     */
    void dropBackup(String name) {
        synchronized (LOCK) {
            File f = new File(dir, name + BACKUP);
            if (f.exists() && !f.delete()) Log.w(TAG, "cannot delete " + f.getName());
        }
    }

    /** Deleted on purpose: its backup goes too, so it cannot come back. Damaged copies stay. */
    void delete(String name) {
        synchronized (LOCK) {
            // The backup first: a crash in between must not leave a lone .bak that load() brings back.
            for (String n : new String[]{name + BACKUP, name}) {
                File f = new File(dir, n);
                if (f.exists() && !f.delete()) Log.w(TAG, "cannot delete " + f.getName());
            }
        }
    }
}
