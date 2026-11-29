package app.pfandcounter;

import android.hardware.camera2.CaptureResult;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

/**
 * Measures the way to a usable camera picture and writes it to the log as one line, e.g.
 * "start timing (cold): create 40, created 90, resume 93, start 94, surface 132, open 142,
 * opened 175, configured 238, frame 340, exposed 520, focused 610". A cold start counts from the
 * moment the system began the process; a later start (back from another app) counts from onResume,
 * or from scanner start when the camera starts without one (after the permission question). "frame" is the first camera picture on the screen, "exposed" the first with settled
 * brightness, "focused" the first sharp one. The line is written once both have settled, or
 * SETTLE_MS after the first frame with what came by then (nothing in front of the lens may never
 * focus), even when no capture result arrives any more. Costs a clock read per phase; nothing is stored. Called from the main thread and from
 * the camera thread (capture results), hence synchronized.
 */
final class StartTiming {
    static final long SETTLE_MS = 3000;

    private static final StringBuilder line = new StringBuilder();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /**
     * Bumped whenever a measurement begins, ends or is dropped: a capture result or a deadline
     * of an earlier start carries an older number and is ignored (a camera thread may outlive
     * stop()'s wait).
     */
    private static int generation;
    /** The clock reading the phases count from, or -1 while no measurement runs. */
    private static long base = -1;
    private static boolean cold;
    /** Only the very first measurement of a process may count from the process start. */
    private static boolean usedProcessStart;
    /** The camera session runs: only a frame after this one is a camera picture. */
    private static boolean sessionReady;
    /** When the first camera frame came (elapsedRealtime), or -1 before. */
    private static long frameAt;
    private static boolean exposed;
    private static boolean focused;
    /** Where the current start counts from, kept after the line is written; -1 once the camera stops. */
    private static long origin = -1;
    private static boolean readLogged;

    private StartTiming() {}

    /** onCreate: a cold start begins, counted from when the system began the process. */
    static synchronized void created() {
        if (usedProcessStart) return; // a recreated screen (rotation, theme) in the same process
        usedProcessStart = true;
        begin(Process.getStartElapsedRealtime(), true);
        mark("create");
    }

    /** onResume: a warm start begins here unless a cold one is already running. */
    static synchronized void resumed() {
        if (base < 0) begin(SystemClock.elapsedRealtime(), false);
        mark("resume");
    }

    /** scanner start: begins a warm start too when no onResume came before it. */
    static synchronized void scannerStarted() {
        if (base < 0) begin(SystemClock.elapsedRealtime(), false);
        mark("start");
    }

    private static void begin(long from, boolean isCold) {
        generation++;
        base = from;
        origin = from;
        readLogged = false;
        cold = isCold;
        sessionReady = false;
        frameAt = -1;
        exposed = false;
        focused = false;
        line.setLength(0);
    }

    /** Notes the phase only while a measurement runs. */
    static synchronized void mark(String phase) {
        if (base < 0) return;
        if (line.length() > 0) line.append(", ");
        line.append(phase).append(' ').append(SystemClock.elapsedRealtime() - base);
    }

    /** The camera session is configured; the next preview frame comes from the camera. */
    static synchronized void configured() {
        mark("configured");
        sessionReady = true;
    }

    /**
     * A preview frame reached the screen. Only the first one after configured() counts: the view
     * also reports an update when it gets its surface back (warm start), long before the camera
     * has opened.
     */
    static synchronized void frame() {
        if (base < 0 || !sessionReady || frameAt >= 0) return;
        mark("frame");
        frameAt = SystemClock.elapsedRealtime();
        if (exposed && focused) { // both settled before the first frame was drawn
            finish();
            return;
        }
        final int gen = generation;
        MAIN.postDelayed(new Runnable() {
            @Override public void run() {
                deadline(gen);
            }
        }, SETTLE_MS);
    }

    /** The number a capture callback keeps, to be handed back with each result. */
    static synchronized int generation() {
        return generation;
    }

    /** True while a measurement waits for capture results; lets the caller skip the lookups. */
    static synchronized boolean wantsResults() {
        return base >= 0 && sessionReady;
    }

    /**
     * A capture result of the preview started under `gen`: notes when brightness and focus first
     * settle. A result from an earlier start, or one after the deadline, is not counted.
     */
    static synchronized void result(int gen, Integer aeState, Integer afState, Long exposureNs,
            Integer iso) {
        if (gen != generation || base < 0 || !sessionReady) return;
        if (frameAt >= 0 && SystemClock.elapsedRealtime() - frameAt >= SETTLE_MS) {
            finish();
            return;
        }
        if (!exposed && aeState != null && (aeState == CaptureResult.CONTROL_AE_STATE_CONVERGED
                || aeState == CaptureResult.CONTROL_AE_STATE_FLASH_REQUIRED
                || aeState == CaptureResult.CONTROL_AE_STATE_LOCKED)) {
            exposed = true;
            mark("exposed");
            if (exposureNs != null && iso != null) {
                line.append(" (").append(exposureNs / 100000 / 10.0).append(" ms, ISO ").append(iso).append(')');
            }
        }
        if (!focused && afState != null && (afState == CaptureResult.CONTROL_AF_STATE_PASSIVE_FOCUSED
                || afState == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED)) {
            focused = true;
            mark("focused");
        }
        if (frameAt >= 0 && exposed && focused) finish();
    }

    /** SETTLE_MS after the first frame: writes what came by then, whether results still arrive or not. */
    private static synchronized void deadline(int gen) {
        if (gen == generation && base >= 0) finish();
    }

    private static void finish() {
        if (!exposed) line.append(", not exposed");
        if (!focused) line.append(", not focused");
        Log.i(Store.TAG, "start timing (" + (cold ? "cold" : "warm") + "): " + line);
        base = -1;
        generation++;
    }

    /** The first barcode read after a start: its own log line, counted from the same point. */
    static synchronized void read() {
        if (origin < 0 || readLogged) return;
        readLogged = true;
        Log.i(Store.TAG, "start timing read (" + (cold ? "cold" : "warm") + "): "
                + (SystemClock.elapsedRealtime() - origin));
    }

    /** The camera stopped before the measurement ended (app left): nothing to report. */
    static synchronized void abandoned() {
        base = -1;
        origin = -1;
        generation++;
    }
}
