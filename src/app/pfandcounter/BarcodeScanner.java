package app.pfandcounter;

import android.app.Activity;
import android.content.Context;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.Size;
import android.view.Surface;
import android.view.TextureView;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.Result;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/**
 * Live camera preview plus barcode decoding, on the plain framework Camera2 API — no support
 * libraries, so the app stays a single small APK.
 *
 * Decoding runs on the camera's own background thread, throttled: at most one attempt every
 * {@link #DECODE_INTERVAL_MS}, and never while the UI has a dialog open.
 */
class BarcodeScanner implements TextureView.SurfaceTextureListener {

    interface Listener {
        void onCode(String code);
        /** A code that is not a product number — a web-address QR code, say. Scanning goes on. */
        void onOtherCode();
        /** One of the CAM_ reasons; the app shows its own text, in the phone's language. */
        void onProblem(int reason);
        /** Whether the camera just opened has a flash; main thread, after every open. */
        void onTorchKnown(boolean available);
        /** The first frame after a problem: the camera works again, whatever onProblem said. */
        void onCameraBack();
        /** Asked on the camera thread: a code the app already knows needs less proof. */
        boolean isKnown(String code);
    }

    /** Why the camera does not work. The UI shows a translated reason. */
    static final int CAM_NONE = 0, CAM_BUSY = 1, CAM_DISABLED = 2, CAM_PERMISSION = 3,
            CAM_PREVIEW = 4, CAM_ERROR = 5;

    private static final long DECODE_INTERVAL_MS = 120;
    private static final long SAME_CODE_COOLDOWN_MS = 1500;
    /** Shorter than the notice stays (MainActivity.onOtherCode), so a code still in view keeps it up. */
    private static final long OTHER_CODE_COOLDOWN_MS = 2000;
    /** A number counts once two frames in a row agree; one noisy frame can invent a valid-looking EAN. */
    private static final long CONFIRM_WINDOW_MS = 600;
    /** Frames that must agree: two for a known code, three for one the app would ask about. */
    private static final int AGREE_KNOWN = 2, AGREE_UNKNOWN = 3;

    private final Activity activity;
    private final TextureView view;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Decoder decoder = new Decoder();

    /** Automatic reopens after a lost camera, refilled by a preview that ran for STABLE_MS. */
    private static final int REOPEN_BUDGET = 5;
    /** A preview lost sooner than this counts as part of the same failure. */
    private static final long STABLE_MS = 10000;
    /**
     * Reopens after another app took the camera; they do not spend REOPEN_BUDGET (split-screen
     * focus switches would use it up), but a device that keeps reporting itself taken stops here.
     */
    private static final int BUSY_BUDGET = 30;
    /** One timed retry after a loss, in case no availability report comes. */
    private static final long FALLBACK_MS = 3000;

    // Camera state below is touched on the main thread only: start/stop, the surface listener,
    // and every camera, session and availability callback run there. The camera thread opens and
    // closes the camera, sets up its streams and decodes the frames. Neither looper ever quits,
    // so a late onOpened always gets closed.
    /**
     * The camera thread, one for the whole app run. Opening and closing a camera blocks for a
     * while, which the screen must not wait for (25.12.2026). Taking turns on one thread keeps the
     * order: a camera is closed before the next start opens one, and no frame of the run before
     * is still being read beside the new one's.
     */
    private static Handler background;
    /** The back camera, once read: it does not change while the app runs. Camera thread only. */
    private static Lens backCamera;
    /** The frame size the camera refused, or null: the next open asks for a smaller one. Camera thread only. */
    private static Size refused;
    /** A session has run: one refused later has another reason than the size. Main thread only. */
    private static boolean sizeWorks;
    private CameraManager manager;
    private CameraDevice camera;
    /** The open in flight; any other callback that turns up is stale and only closes its device. */
    private DeviceCallback opening;
    private CameraCaptureSession session;
    private CaptureRequest.Builder request;
    /** Set on the main thread; the camera thread reads it to drop frames of a reader given up. */
    private volatile ImageReader imageReader;
    /** The camera in use, or the last one; null until the first open. */
    private Lens lens;
    private boolean torchOn;
    private boolean started;
    /** The camera was taken away or failed; reopen once it is free again. */
    private boolean waiting;
    private int reopensLeft;
    private int busyReopensLeft;
    /** The one timed retry of a start whose open was refused as "disabled" is spent. */
    private boolean disabledRetried;
    /** The CAM_ reason of the last loss or failed open, or -1. */
    private int lastReason = -1;
    /** When the current preview started (elapsedRealtime), or -1 while none runs. */
    private long configuredAt = -1;
    /** Bumped by every new or dropped session; a callback of an older one only cleans up. */
    private volatile int sessionGen;
    /** The preview surface of the current session, released when it is replaced or closed. */
    private Surface previewSurface;
    /** Set by start(): the availability callback's first reports are ignored. */
    private boolean settling;
    /** Bumped by start() and stop(); only the settle runnable of the current start clears settling. */
    private int settleToken;

    // Check delivery on the main thread, before starting either cooldown. A dialog can open
    // and close again while a frame is still being decoded (C-012).
    static final class Delivery {
        volatile int generation;
        volatile boolean paused;
        /**
         * When each barcode last counted. With only the last one kept, two bottles in view at once
         * counted in turn, several times a second (25.12.2026).
         */
        private final Map<String, Long> countedAt = new HashMap<>();
        private long lastOtherAt;

        void pause(boolean value) {
            if (value != paused) {
                paused = value;
                generation++;
            }
        }

        boolean accept(int frame, boolean started, String code, long now) {
            if (!started || paused || frame != generation) return false;
            if (code == null) {
                if (now - lastOtherAt < OTHER_CODE_COOLDOWN_MS) return false;
                lastOtherAt = now;
            } else {
                Long before = countedAt.get(code);
                if (before != null && now - before < SAME_CODE_COOLDOWN_MS) return false;
                counted(code, now);
            }
            return true;
        }

        /** The pause before `code` may count again runs from `now`. */
        void counted(String code, long now) {
            countedAt.values().removeIf(at -> now - at >= SAME_CODE_COOLDOWN_MS);
            countedAt.put(code, now);
        }

        /** Every barcode may count again at once. */
        void forget() {
            countedAt.clear();
        }
    }

    private final Delivery delivery = new Delivery();
    /** Set by a problem, cleared by the next frame — so a short outage does not leave its notice behind. */
    private volatile boolean troubled;
    private long lastDecodeAt;
    private String candidate;
    private long candidateAt;
    private int agreeing;
    private byte[] yBuffer;

    BarcodeScanner(Activity activity, TextureView view, Listener listener) {
        this.activity = activity;
        this.view = view;
        this.listener = listener;
    }

    /** Main thread. */
    void start() {
        if (started) return;
        delivery.generation++;
        started = true;
        StartTiming.scannerStarted();
        waiting = false;
        reopensLeft = REOPEN_BUDGET;
        busyReopensLeft = BUSY_BUDGET;
        disabledRetried = false;
        lastReason = -1;
        if (background == null) {
            HandlerThread thread = new HandlerThread("camera");
            thread.start();
            background = new Handler(thread.getLooper());
        }
        manager = (CameraManager) activity.getSystemService(Context.CAMERA_SERVICE);
        view.setSurfaceTextureListener(this);
        settling = true;
        final int token = ++settleToken;
        final CameraManager cameras = manager;
        background.post(() -> {
            if (cameras != null) cameras.registerAvailabilityCallback(availability, main);
            // The callback's first reports are on the main queue by now and are ignored, so a failed
            // first open is not retried (and reported) a second time at once.
            main.post(() -> {
                if (token == settleToken) settling = false;
            });
        });
        // Not only once the view is ready: opening takes about as long as drawing the first screen.
        openCamera();
    }

    /** Main thread. Safe to call twice, and while the camera is still opening. */
    void stop() {
        started = false;
        delivery.generation++;
        StartTiming.abandoned();
        waiting = false;
        settleToken++;
        main.removeCallbacks(fallback);
        if (opening != null) opening.dropped = true;
        opening = null; // its onOpened will close the device
        final CameraManager cameras = manager;
        if (cameras != null) background.post(() -> cameras.unregisterAvailabilityCallback(availability));
        // A surface that turns ready after this must not open the camera in the background.
        view.setSurfaceTextureListener(null);
        closeCamera();
    }

    /** True while the UI is busy (a dialog is up) — frames are then dropped, not queued. */
    void setPaused(boolean paused) {
        delivery.pause(paused);
    }

    boolean isTorchAvailable() {
        return lens != null && lens.torch;
    }

    void toggleTorch() {
        if (!isTorchAvailable() || request == null || session == null) return;
        setTorch(!torchOn);
        if (!repeat()) setTorch(!torchOn); // refused: the light stayed as it was
    }

    private void setTorch(boolean on) {
        torchOn = on;
        request.set(CaptureRequest.FLASH_MODE,
                on ? CaptureRequest.FLASH_MODE_TORCH : CaptureRequest.FLASH_MODE_OFF);
    }

    /** Lets the same barcode be scanned again right away (after the user edits a line). */
    void forgetLastCode() {
        delivery.forget();
    }

    /** `code` was counted without the camera's own report: in view it counts again after the usual pause. */
    void counted(String code) {
        delivery.counted(code, SystemClock.elapsedRealtime());
    }

    // --- camera plumbing ---------------------------------------------------

    /** What the app needs to know of a camera. */
    private static final class Lens {
        final String id;
        /** The size of its frames, for the preview and the decoder alike. */
        final Size frame;
        final boolean torch;
        /** On the back of the phone; another one only stands in until such a camera is found. */
        final boolean back;
        private final CameraCharacteristics traits;

        Lens(String id, Size frame, boolean torch, boolean back, CameraCharacteristics traits) {
            this.id = id;
            this.frame = frame;
            this.torch = torch;
            this.back = back;
            this.traits = traits;
        }

        /**
         * Its mounting angle; 90 on nearly every phone. Asked anew each time: since Android 12L it
         * may change when a foldable phone is folded.
         */
        int orientation() {
            Integer mounted = traits.get(CameraCharacteristics.SENSOR_ORIENTATION);
            return mounted != null ? mounted : 90;
        }
    }

    /** Main thread. Does nothing when stopped, already open, or an open is in flight. */
    private void openCamera() {
        if (!started || camera != null || opening != null) return;
        final CameraManager cameras = manager;
        if (cameras == null) {
            problem(CAM_NONE, "no camera service");
            return;
        }
        final DeviceCallback callback = new DeviceCallback();
        opening = callback;
        background.post(() -> open(cameras, callback));
    }

    /** Camera thread: finds the camera and opens it. The main thread hears what came of it. */
    private void open(CameraManager cameras, final DeviceCallback callback) {
        if (callback.dropped) return; // the app was left before its turn came
        try {
            final Lens chosen = backCamera != null ? backCamera : pickBackCamera(cameras);
            if (chosen == null) {
                openFailed(callback, CAM_NONE, "no camera found");
                return;
            }
            backCamera = chosen.back ? chosen : null;
            final ImageReader reader = ImageReader.newInstance(chosen.frame.getWidth(),
                    chosen.frame.getHeight(), ImageFormat.YUV_420_888, 2);
            reader.setOnImageAvailableListener(onFrame, background);
            main.post(() -> {
                if (opening == callback) use(chosen, reader);
                else reader.close();
            });
            StartTiming.mark("open");
            cameras.openCamera(chosen.id, callback, main);
        } catch (CameraAccessException e) {
            Log.w(Store.TAG, Store.failure("openCamera failed", e));
            openFailed(callback, accessReason(e), "openCamera: reason " + e.getReason());
        } catch (SecurityException e) {
            Log.w(Store.TAG, Store.failure("openCamera failed", e));
            openFailed(callback, CAM_PERMISSION, "openCamera: no permission");
        } catch (RuntimeException e) { // a camera that is gone (bad argument), or a fault in the phone's driver
            Log.w(Store.TAG, Store.failure("openCamera failed", e));
            openFailed(callback, CAM_ERROR, "openCamera: " + e.getClass().getSimpleName());
        }
    }

    /** Main thread: the camera about to open, with the reader for its frames. */
    private void use(Lens chosen, ImageReader reader) {
        lens = chosen;
        closeReader();
        imageReader = reader;
        configureTransform(view.getWidth(), view.getHeight());
        listener.onTorchKnown(chosen.torch);
    }

    /** Camera thread: no device came of this open. */
    private void openFailed(final DeviceCallback callback, final int reason, final String detail) {
        backCamera = null; // look again next time
        main.post(() -> notOpened(callback, reason, detail));
    }

    /**
     * Main thread: no device came of this open. Android mostly tells it twice, to the callback and
     * by an exception; the callback is heard first, and the second word finds another open or none.
     */
    private void notOpened(DeviceCallback callback, int reason, String detail) {
        if (opening != callback) return; // told already, or the app was left meanwhile
        opening = null;
        if (!started) return;
        problem(reason, detail);
        if (reason == CAM_NONE || reason == CAM_PERMISSION) return;
        // "Disabled" can also mean that the system does not see the app in front yet, and before
        // Android 10 nothing reports the end of that: one timed try, not a notice every 3 s.
        boolean once = reason == CAM_DISABLED && !disabledRetried;
        if (once) disabledRetried = true;
        boolean taken = reason == CAM_BUSY || reason == CAM_DISABLED;
        if (taken && !once) {
            lastReason = reason;
            waiting = true; // try again once it is free
        } else {
            waitForCamera(reason); // a fault of the camera itself may never be reported as over
        }
        if (taken && callback.freed) reopen(false);
    }

    /**
     * Main thread: an automatic reopen after a lost camera, within the budget. Only an
     * availability report (`timed` false) may reopen for free after another app took the camera;
     * the timed fallback always spends REOPEN_BUDGET, so nothing loops on a timer.
     */
    private void reopen(boolean timed) {
        if (settling || !started || !waiting || camera != null || opening != null) return;
        boolean busy = lastReason == CAM_BUSY && !timed;
        if (busy ? busyReopensLeft <= 0 : reopensLeft <= 0) {
            // A spent timer leaves the wait to the availability callback, which may be free.
            if (timed) return;
            waiting = false;
            main.removeCallbacks(fallback);
            Log.w(Store.TAG, "camera reopen given up until the app comes back");
            return;
        }
        if (busy) {
            busyReopensLeft--;
        } else {
            reopensLeft--;
        }
        waiting = false;
        main.removeCallbacks(fallback);
        Log.i(Store.TAG, "camera free again, reopening");
        openCamera();
    }

    private final Runnable fallback = new Runnable() {
        @Override public void run() {
            reopen(true);
        }
    };

    /** Main thread: the camera is gone or unusable; reopen once it is free (or after a while). */
    private void waitForCamera(int reason) {
        lastReason = reason;
        waiting = true;
        main.removeCallbacks(fallback);
        main.postDelayed(fallback, FALLBACK_MS);
    }

    private final CameraManager.AvailabilityCallback availability = new CameraManager.AvailabilityCallback() {
        /** After MAX_CAMERAS_IN_USE another camera closing frees ours too, so any id counts then. */
        @Override public void onCameraAvailable(String id) {
            noteFree();
            if (lens != null && id.equals(lens.id) || lastReason == CAM_BUSY) reopen(false);
        }

        /** Focus moved between apps sharing the screen: now we may win the camera back. */
        @Override public void onCameraAccessPrioritiesChanged() {
            noteFree();
            reopen(false);
        }

        /** An open is on its way: should it fail as taken, that was before this report. */
        private void noteFree() {
            if (opening != null && !settling) opening.freed = true;
        }
    };

    /** Camera thread. The back camera, or else the first one that names usable frames, or null. */
    private static Lens pickBackCamera(CameraManager manager) throws CameraAccessException {
        Lens other = null;
        for (String id : manager.getCameraIdList()) {
            CameraCharacteristics c = manager.getCameraCharacteristics(id);
            Integer facing = c.get(CameraCharacteristics.LENS_FACING);
            boolean back = facing != null && facing == CameraCharacteristics.LENS_FACING_BACK;
            if (!back && other != null) continue;
            StreamConfigurationMap map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            Size frame = map == null ? null : pickSize(usableSizes(map), refused);
            if (frame == null) continue;
            Boolean flash = c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE);
            Lens found = new Lens(id, frame, flash != null && flash, back, c);
            if (back) return found;
            other = found;
        }
        return other;
    }

    /**
     * Frame sizes both the decoder (YUV) and the preview (SurfaceTexture) can take, so one size
     * serves both streams of the session; a camera that names none in common keeps its YUV sizes,
     * as before. Never null (F-021, 19.11.2026).
     */
    static Size[] usableSizes(StreamConfigurationMap map) {
        Size[] yuv = map.getOutputSizes(ImageFormat.YUV_420_888);
        if (yuv == null || yuv.length == 0) return new Size[0];
        Size[] preview = map.getOutputSizes(SurfaceTexture.class);
        if (preview == null || preview.length == 0) return yuv;
        java.util.List<Size> both = new java.util.ArrayList<Size>();
        for (Size s : yuv) if (Arrays.asList(preview).contains(s)) both.add(s);
        return both.isEmpty() ? yuv : both.toArray(new Size[0]);
    }

    /**
     * The largest frames asked for (width, height). A weak camera has to offer preview and frames
     * together only up to the size of its screen; one that refuses the pair is asked for the next
     * smaller ones instead of the same again (26.12.2026).
     */
    private static final int[][] LARGEST = {{1600, Integer.MAX_VALUE}, {1280, 720}, {640, 480}};

    /**
     * Around 1280x720 is the sweet spot: enough detail for a thin EAN, cheap enough to decode.
     * Smaller than `refused` where possible. Null when there is nothing to choose from (F-021,
     * 19.11.2026).
     */
    static Size pickSize(Size[] choices, Size refused) {
        if (choices == null || choices.length == 0) return null;
        for (int[] largest : LARGEST) {
            Size best = null;
            for (Size s : choices) {
                if (s.getWidth() > largest[0] || s.getHeight() > largest[1] || pixels(s) < 300000) continue;
                if (best == null || pixels(s) > pixels(best)) best = s;
            }
            if (best != null && (refused == null || pixels(best) < pixels(refused))) return best;
        }
        if (refused == null) return choices[0];
        Size next = null; // one between those steps, or a tiny one
        for (Size s : choices) if (pixels(s) < pixels(refused) && (next == null || pixels(s) > pixels(next))) next = s;
        return next != null ? next : refused;
    }

    private static long pixels(Size s) {
        return (long) s.getWidth() * s.getHeight();
    }

    /** One per open, delivered on the main thread; only the current one may touch the state. */
    private final class DeviceCallback extends CameraDevice.StateCallback {
        /** The app was left: an open whose turn has not come yet need not happen. */
        volatile boolean dropped;
        /** The camera was reported free after this open was asked for. */
        boolean freed;

        @Override public void onOpened(CameraDevice device) {
            if (opening != this || !started) {
                background.post(device::close); // stopped (or superseded) while it was opening
                return;
            }
            opening = null;
            camera = device;
            StartTiming.mark("opened");
            createSession();
        }

        @Override public void onDisconnected(CameraDevice device) {
            lost(device, CAM_BUSY, "disconnected");
        }

        @Override public void onError(CameraDevice device, int error) {
            lost(device, errorReason(error), "device error " + error);
        }

        /** Closing twice is harmless; only a current device reports and waits to come back. */
        private void lost(CameraDevice device, int reason, String detail) {
            if (opening == this) {
                background.post(device::close);
                notOpened(this, reason, detail);
                return;
            }
            boolean current = camera == device;
            // Only a preview that ran a while earns new reopens; one that dies right after it
            // starts would otherwise loop open, configure, lose for ever.
            if (current && configuredAt >= 0 && SystemClock.elapsedRealtime() - configuredAt > STABLE_MS) {
                reopensLeft = REOPEN_BUDGET;
                busyReopensLeft = BUSY_BUDGET;
            }
            if (camera == device) closeCamera();
            else background.post(device::close);
            if (!current || !started) return;
            Log.w(Store.TAG, "camera lost: " + detail);
            problem(reason, detail);
            // The availability callback reopens: when the other app lets go, or, after a fault
            // of our own, as soon as the close above has gone through. A timer backs it up once.
            waitForCamera(reason);
        }
    }

    private static int errorReason(int error) {
        switch (error) {
            case CameraDevice.StateCallback.ERROR_CAMERA_IN_USE:
            case CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE:
                return CAM_BUSY;
            case CameraDevice.StateCallback.ERROR_CAMERA_DISABLED:
                return CAM_DISABLED;
            default:
                return CAM_ERROR;
        }
    }

    private static int accessReason(CameraAccessException e) {
        switch (e.getReason()) {
            case CameraAccessException.CAMERA_IN_USE:
            case CameraAccessException.MAX_CAMERAS_IN_USE:
                return CAM_BUSY;
            case CameraAccessException.CAMERA_DISABLED:
                return CAM_DISABLED;
            default:
                return CAM_ERROR;
        }
    }

    /** Main thread. Needs an open camera and a ready surface; a new session replaces the old. */
    private void createSession() {
        SurfaceTexture texture = view.getSurfaceTexture();
        if (texture == null || camera == null || imageReader == null) return;
        texture.setDefaultBufferSize(lens.frame.getWidth(), lens.frame.getHeight());
        final Surface preview = new Surface(texture);
        final Surface frames = imageReader.getSurface();
        final CameraDevice device = camera;
        final int gen = ++sessionGen;
        // Setting up the streams blocks for a while: keep it off the main thread.
        background.post(() -> {
            if (gen == sessionGen) configureSession(device, preview, frames, gen);
            else preview.release(); // stopped, lost or replaced before its turn came
        });
    }

    /**
     * Main thread: the open camera got no session. Closing it lets the availability callback
     * (or the timer) reopen within the budget instead of leaving an open camera with no preview.
     */
    private void giveUpDevice(int reason, String detail) {
        closeCamera();
        waitForCamera(reason);
        problem(reason, detail);
    }

    /** Main thread: frees the surface of a session that failed or was replaced before it ran. */
    private void dropped(Surface preview) {
        if (preview != previewSurface) preview.release();
    }

    // Only the current session may close the camera and spend a retry (C-013).
    static boolean current(boolean started, int generation, int expected, boolean sameDevice) {
        return started && generation == expected && sameDevice;
    }

    /** Camera thread. The session callbacks come back on the main thread. */
    private void configureSession(final CameraDevice device, final Surface preview, Surface frames,
            final int gen) {
        // A camera lost meanwhile is told twice as well: onConfigureFailed and the exception.
        final boolean[] cameraGone = {false};
        try {
            final CaptureRequest.Builder builder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            builder.addTarget(preview);
            builder.addTarget(frames);
            builder.set(CaptureRequest.CONTROL_AF_MODE,
                    CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            device.createCaptureSession(Arrays.asList(preview, frames),
                    new CameraCaptureSession.StateCallback() {
                        @Override public void onConfigured(CameraCaptureSession configured) {
                            if (!current(started, gen, sessionGen, camera == device)) {
                                configured.close(); // stopped, lost or replaced meanwhile
                                dropped(preview);
                                return;
                            }
                            if (previewSurface != null) previewSurface.release(); // the old session's
                            previewSurface = preview;
                            // A replacing session keeps the light as the button shows it.
                            if (torchOn) {
                                builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH);
                            }
                            request = builder;
                            session = configured;
                            configuredAt = SystemClock.elapsedRealtime();
                            StartTiming.configured();
                            main.removeCallbacks(fallback);
                            // The first request is part of startup. A failed one leaves no frames
                            // and may never trigger a device error on its own (C-013).
                            if (repeat()) sizeWorks = true;
                            else if (current(started, gen, sessionGen, camera == device)) {
                                giveUpDevice(CAM_PREVIEW, "first preview request failed");
                            }
                        }

                        @Override public void onConfigureFailed(CameraCaptureSession configured) {
                            configured.close();
                            dropped(preview);
                            if (!current(started, gen, sessionGen, camera == device)) return;
                            if (!sizeWorks) { // the next open asks for smaller frames
                                final Size tooLarge = lens.frame;
                                background.post(() -> {
                                    if (cameraGone[0]) return;
                                    refused = tooLarge;
                                    backCamera = null;
                                });
                            }
                            giveUpDevice(CAM_PREVIEW, "configure failed");
                        }
                    }, main);
        } catch (final CameraAccessException e) {
            cameraGone[0] = true;
            Log.w(Store.TAG, Store.failure("createSession failed", e));
            main.post(new Runnable() {
                @Override public void run() {
                    dropped(preview);
                    if (current(started, gen, sessionGen, camera == device)) {
                        giveUpDevice(accessReason(e), "createSession: reason " + e.getReason());
                    }
                }
            });
        } catch (IllegalStateException | IllegalArgumentException e) {
            Log.w(Store.TAG, Store.failure("createSession failed", e));
            main.post(new Runnable() {
                @Override public void run() {
                    dropped(preview);
                    if (current(started, gen, sessionGen, camera == device)) {
                        giveUpDevice(CAM_PREVIEW, "invalid preview session");
                    }
                }
            });
        }
    }

    /**
     * Tells StartTiming when brightness and focus settle after a start; idle otherwise. Keeps the
     * measurement it was made for, so a late result of an earlier start is not counted.
     */
    private final class TimingCallback extends CameraCaptureSession.CaptureCallback {
        private final int gen = StartTiming.generation();
        private boolean done;

        @Override public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest r,
                TotalCaptureResult result) {
            if (!StartTiming.wantsResults()) {
                // Measured: from now on without this callback, which woke the main thread for every
                // frame as long as the camera ran (25.12.2026).
                if (!done && s == session) repeat();
                done = true;
                return;
            }
            StartTiming.result(gen, result.get(CaptureResult.CONTROL_AE_STATE),
                    result.get(CaptureResult.CONTROL_AF_STATE),
                    result.get(CaptureResult.SENSOR_EXPOSURE_TIME),
                    result.get(CaptureResult.SENSOR_SENSITIVITY));
        }
    }

    private boolean repeat() {
        if (session == null || request == null) return false;
        // The timing results come on the main thread: on the camera thread a running decode
        // would hold them back and make the picture look later settled than it was.
        TimingCallback timing = StartTiming.wantsResults() ? new TimingCallback() : null;
        return submit(() -> session.setRepeatingRequest(request.build(), timing, timing == null ? null : main),
                e -> Log.w(Store.TAG, Store.failure("setRepeatingRequest failed", e)));
    }

    interface PreviewRequest {
        void send() throws CameraAccessException;
    }

    // Rejected requests need the same startup recovery as a camera access failure (C-013).
    static boolean submit(PreviewRequest request, java.util.function.Consumer<Exception> failed) {
        try {
            request.send();
            return true;
        } catch (CameraAccessException | IllegalStateException | IllegalArgumentException e) {
            failed.accept(e);
            return false;
        }
    }

    /**
     * Main thread. Lets go of the camera with all that belongs to it; idempotent. The closing
     * itself runs on the camera thread, behind the frame being read there.
     */
    private void closeCamera() {
        final CameraCaptureSession oldSession = session;
        final CameraDevice oldCamera = camera;
        final Surface oldPreview = previewSurface;
        torchOn = false;
        sessionGen++; // a session still configuring for it only cleans up
        delivery.generation++; // a frame of it still being decoded no longer counts (C-012)
        configuredAt = -1;
        session = null;
        request = null;
        camera = null;
        previewSurface = null;
        if (oldCamera != null) {
            background.post(() -> {
                if (oldSession != null) oldSession.close();
                oldCamera.close();
                if (oldPreview != null) oldPreview.release();
            });
        }
        closeReader();
    }

    /**
     * Main thread. The reader closes on the camera thread, after the frame being decoded there:
     * closing it frees the picture's memory, and reading that afterwards ends the app without an
     * exception to catch (Image.close: "undefined behavior"; 21.12.2026). A frame still waiting in
     * it no longer counts, nor does it pass for a camera that works again.
     */
    private void closeReader() {
        final ImageReader old = imageReader;
        imageReader = null;
        if (old != null) background.post(old::close);
    }

    /** For the test intent: the same path a real camera error takes. */
    void simulateProblem() {
        problem(CAM_ERROR, "test", true);
    }

    private void problem(final int reason, String detail) {
        problem(reason, detail, false);
    }

    /** `evenStopped`: the test way in, which comes before the camera starts. */
    private void problem(final int reason, String detail, final boolean evenStopped) {
        Log.w(Store.TAG, "camera problem " + reason + ": " + detail);
        main.post(new Runnable() {
            @Override public void run() {
                // Posted before stop() and run after it: the app was left, nothing to tell (F-005, 19.11.2026).
                if (!started && !evenStopped) return;
                listener.onProblem(reason);
                // Only now: a frame arriving earlier would take back a notice not yet shown.
                troubled = true;
            }
        });
    }

    // --- decoding ----------------------------------------------------------

    private final ImageReader.OnImageAvailableListener onFrame = new ImageReader.OnImageAvailableListener() {
        @Override public void onImageAvailable(ImageReader source) {
            final int frame = delivery.generation;
            // Closed only after this frame (closeReader): after a quick restart a late one would pass
            // for the new run's. Checked after the generation, so a restart in between is caught too.
            if (source != imageReader) return;
            Image image = null;
            try {
                image = source.acquireLatestImage();
                if (image == null) return;
                if (troubled) {
                    troubled = false;
                    Log.i(Store.TAG, "camera frames again after a problem");
                    main.post(new Runnable() {
                        @Override public void run() {
                            if (started) listener.onCameraBack();
                            else troubled = true; // the app was just left: the next start reports it
                        }
                    });
                }
                // Intervals on the monotonic clock: a wall-clock jump back (time sync) froze the
                // cooldowns (F-021, 19.11.2026).
                long now = SystemClock.elapsedRealtime();
                if (delivery.paused || now - lastDecodeAt < DECODE_INTERVAL_MS) return;
                lastDecodeAt = now;
                Result read = decode(image);
                if (read == null) return;
                String code = ProductCode.of(read.getBarcodeFormat(), read.getText());
                if (code == null) {
                    main.post(new Runnable() {
                        @Override public void run() {
                            if (delivery.accept(frame, started, null, now)) listener.onOtherCode();
                        }
                    });
                    return;
                }
                // Measured 25.09. on 1 500 drawn frames: 3 invented numbers from one frame each.
                // Two agreeing frames cost about 0.1 s and leave a fluke nothing to repeat.
                // UPC-E is a short North American form; read off a German EAN-13 it invents a
                // number. 29.09.2026: a kefir bottle, 4104060031960, came back as UPC-E 11040634;
                // the shipped list holds six such 8-digit phantoms, e.g. 11051204 for a
                // 4105120… beer. So an unknown UPC-E is never asked about; the camera keeps
                // looking and finds the real code.
                if (read.getBarcodeFormat() == BarcodeFormat.UPC_E && !listener.isKnown(code)) return;
                // An unknown code asks for a third: a misread there gets learned, not just counted.
                // The window runs from the end of the last read: a phone that needs longer than it for
                // one frame never got two to agree (25.12.2026).
                agreeing = code.equals(candidate) && now - candidateAt < CONFIRM_WINDOW_MS ? agreeing + 1 : 1;
                candidate = code;
                candidateAt = SystemClock.elapsedRealtime();
                if (agreeing < AGREE_KNOWN) return;
                if (agreeing < AGREE_UNKNOWN && !listener.isKnown(code)) return;
                final String found = code;
                main.post(new Runnable() {
                    @Override public void run() {
                        if (!delivery.accept(frame, started, found, now)) return;
                        StartTiming.read();
                        listener.onCode(found);
                    }
                });
            } catch (IllegalStateException e) {
                Log.w(Store.TAG, Store.failure("frame dropped", e));
            } finally {
                if (image != null) image.close();
            }
        }
    };

    /** Copies the frame's grey values out of the camera's memory and reads them (Decoder.readFrame). */
    private Result decode(Image image) {
        Image.Plane plane = image.getPlanes()[0];
        ByteBuffer buffer = plane.getBuffer();
        int rowStride = plane.getRowStride();
        int width = image.getWidth();
        int height = image.getHeight();
        int needed = rowStride * height;
        if (yBuffer == null || yBuffer.length < needed) yBuffer = new byte[needed];
        buffer.get(yBuffer, 0, Math.min(needed, buffer.remaining()));
        Decoder.closeUp(yBuffer, rowStride, width, height);
        return decoder.readFrame(yBuffer, width, width, height);
    }

    // --- TextureView -------------------------------------------------------

    @Override public void onSurfaceTextureAvailable(SurfaceTexture texture, int width, int height) {
        // stop() removes this listener; the check covers a call already under way.
        if (!started) return;
        StartTiming.mark("surface");
        configureTransform(width, height);
        if (camera != null) createSession(); // otherwise onOpened does, once start()'s open is through
    }

    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int width, int height) {
        configureTransform(width, height);
    }

    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
        return true;
    }

    /** Every new preview frame; the first camera frame after a start ends the timing. */
    @Override public void onSurfaceTextureUpdated(SurfaceTexture texture) {
        StartTiming.frame();
        // Turned from one long side to the other the view keeps its size, so nothing else tells. Not
        // asked at every frame: before Android 11 each time is a request to the system.
        long now = SystemClock.uptimeMillis();
        if (now - rotationAskedAt < 250) return;
        rotationAskedAt = now;
        if (rotation() != shownRotation) configureTransform(view.getWidth(), view.getHeight());
    }

    private long rotationAskedAt;

    /** The screen's rotation the preview was last fitted to (Surface.ROTATION_…). */
    private int shownRotation;

    private int rotation() {
        android.view.Display display = view.getDisplay();
        return display == null ? Surface.ROTATION_0 : display.getRotation();
    }

    /**
     * {scale x, scale y, degrees} that fill the view with an upright, undistorted picture. The
     * system turns the picture for the phone's natural position only. Android 16 no longer keeps
     * the app upright on tablets and unfolded phones (600 dp and more), so a turned screen is
     * turned back here (21.12.2026).
     */
    static float[] fit(float viewWidth, float viewHeight, float bufferWidth, float bufferHeight, int rotation) {
        boolean sideways = rotation % 2 != 0;
        float scale = Math.max(viewWidth / (sideways ? bufferHeight : bufferWidth),
                viewHeight / (sideways ? bufferWidth : bufferHeight));
        return new float[]{bufferWidth * scale / viewWidth, bufferHeight * scale / viewHeight, -90f * rotation};
    }

    /**
     * The camera fills the whole view regardless of shape; without this the preview is stretched,
     * which also stretches the barcode and costs reads.
     */
    private void configureTransform(int viewWidth, int viewHeight) {
        if (lens == null || viewWidth == 0 || viewHeight == 0) return;
        // A sensor mounted at 90 or 270 degrees is landscape and the screen is not; the rare one at
        // 0 or 180 is not turned (F-021, 19.11.2026: only the aspect, the system turns the picture).
        boolean turned = lens.orientation() % 180 != 0;
        float bufferWidth = turned ? lens.frame.getHeight() : lens.frame.getWidth();
        float bufferHeight = turned ? lens.frame.getWidth() : lens.frame.getHeight();
        shownRotation = rotation();
        float[] fit = fit(viewWidth, viewHeight, bufferWidth, bufferHeight, shownRotation);
        Matrix matrix = new Matrix();
        matrix.setScale(fit[0], fit[1], viewWidth / 2f, viewHeight / 2f);
        matrix.postRotate(fit[2], viewWidth / 2f, viewHeight / 2f);
        final Matrix result = matrix;
        main.post(new Runnable() {
            @Override public void run() {
                view.setTransform(result);
            }
        });
    }
}
