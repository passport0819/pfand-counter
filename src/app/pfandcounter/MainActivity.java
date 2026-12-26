package app.pfandcounter;

import android.Manifest;
import android.app.UiModeManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.os.Bundle;
import android.os.LocaleList;
import android.os.VibrationEffect;
import android.text.InputType;
import android.os.Vibrator;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.TextureView;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.os.LocaleListCompat;

import com.google.android.material.color.DynamicColors;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The whole app: preview on top, running total, the lines, and the by-hand buttons. */
public class MainActivity extends AppCompatActivity implements BarcodeScanner.Listener {

    private static final int REQUEST_CAMERA = 11;
    /** How long an unknown barcode waits for Open Food Facts before the app asks anyway. */
    private static final int CHECK_WAIT_MS = 3000;
    /** The list as it was before the last reset, until the next bottle is counted. */
    private static final String UNDO_FILE = "undo.json";

    private Store store;
    private DepositRules rules;
    private CountSession session;
    private Stats stats;
    /** The optional return history (FEAT-006); see History. */
    private History history;
    ProductLookup lookup;
    /** Product names kept on the phone (names.json); see SavedNames. */
    private SavedNames names;
    /** The optional features of a local build; one that does nothing in the published app. */
    private Addon addon;
    BarcodeScanner scanner;
    /** Null unless this build carries one, see ExtraSource. */
    private ExtraSource extra;
    private final Set<String> extraAsked = new HashSet<String>();
    /** The extra source has not answered within EXTRA_WAIT_MS; not asked again until it does. */
    private boolean extraStuck;
    private static final int EXTRA_WAIT_MS = 6000;
    private final ExecutorService extraPool = Executors.newSingleThreadExecutor();

    private TextView totalView;
    private TextView breakdownView;
    private TextView countView;
    private TextView hintView;
    private TextView checkBanner;
    private ListView listView;
    private Button torchButton;
    private Button resetButton;
    private Button shareButton;
    private Button sortButton;
    /** "Undo last" (18.11.2026): takes back the last count while nothing else has changed since. */
    private Button undoButton;
    private final LastCount lastCount = new LastCount();
    /**
     * Between onResume and onPause (F-005, 19.11.2026): a camera read or a typed barcode arriving
     * while the app is being left is dropped, not counted in the background.
     */
    private boolean resumed;
    /**
     * From onPause to the next onResume (F-004, 19.11.2026): a window closed because the app is
     * left opens no other one (its "back" to Settings or About). Everything simply closes, as the
     * main windows already did (decided 19.11.2026).
     */
    private boolean leaving;
    private LineAdapter adapter;
    /**
     * The system's file picker for the learned barcodes (19.11.2026, G347): the user picks where
     * the file goes and which one comes in, so the app needs no storage permission. Registered
     * here, before the screen starts, as the activity result API requires.
     */
    private final ActivityResultLauncher<String> backupSave = registerForActivityResult(
            new ActivityResultContracts.CreateDocument(LearnedBackup.MIME), this::saveLearnedTo);
    private final ActivityResultLauncher<String[]> backupLoad = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(), this::loadLearnedFrom);
    /**
     * A file read while no screen was in front: its preview opens in the next onResume, whichever
     * screen that is. The one that asked may have been rebuilt meanwhile (dark mode).
     */
    private static java.util.Map<String, DepositRules.Rule> backupPending;
    /** The screen last in front; the current one when a rebuilt one's file arrives. */
    private static java.lang.ref.WeakReference<MainActivity> front = new java.lang.ref.WeakReference<>(null);
    /**
     * The file picker for the history closed (the page itself closed when the picker came up):
     * onResume opens the history page again instead of leaving the user on the main screen.
     */
    private boolean historyPending;
    /** The return history as a file, again through the system's file picker (FEAT-006, 26.11.2026). */
    private final ActivityResultLauncher<String> historyCsv = registerForActivityResult(
            new ActivityResultContracts.CreateDocument("text/csv"), this::saveHistoryCsvTo);
    private final ActivityResultLauncher<String> historyPdf = registerForActivityResult(
            new ActivityResultContracts.CreateDocument("application/pdf"), this::saveHistoryPdfTo);

    /** When another app (file picker, browser, share sheet) was last asked for (uptimeMillis). */
    private long outsideAt;

    AlertDialog openDialog;

    /**
     * Check only mode (FEAT-008, 25.11.2026): a scan or typed code only shows its deposit. Static,
     * so a new language or design (which rebuilds the screen) keeps it; a restart of the app ends it.
     */
    private static boolean checkOnly;
    /** "Add crate" from the app shortcuts, not opened yet; camera reads wait with it. */
    private boolean crateAsked;
    /** The reset button's own text colour, for when it offers undo instead of clearing. */
    private android.content.res.ColorStateList resetPlain;
    /** The unknown barcode being looked up right now, before anything is asked. */
    private String checking;
    /**
     * Moves on with every check and when the app is left, so a late answer for an earlier check of
     * the same barcode (scanned, app left, then typed) is dropped instead of taking the new one's place.
     */
    private int checkTicket;
    private ToneGenerator tone;
    private Vibrator vibrator;

    @Override protected void onCreate(Bundle state) {
        StartTiming.created();
        super.onCreate(state);
        // After super.onCreate: AppCompat may put AppTheme over the theme again there (a design or
        // language other than the phone's), which took the wallpaper colours away and left dark text
        // on dark buttons in the light design of a monochrome phone (21.12.2026).
        // Wallpaper colours only on Android 14 and later, where the app's own colour resources
        // follow the wallpaper too (values-v34). On 12 and 13 they would recolour only the
        // Material parts and leave the rest green, so those keep the app's green (F-001, 19.11.2026).
        if (android.os.Build.VERSION.SDK_INT >= 34) DynamicColors.applyToActivityIfAvailable(this);
        // The black design lies over the wallpaper colours: pure black instead of their dark grey. Only
        // over the dark ones: on a light screen it would be dark letters on black (see designBack).
        if (isBlack(this) && isNight(getResources().getConfiguration())) {
            getTheme().applyStyle(R.style.ThemeOverlay_Pfand_Black, true);
        }
        designBack();
        setContentView(R.layout.main);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        store = new Store(this);
        store.setOnWriteFailed(new Runnable() {
            @Override public void run() {
                saveFailed();
            }
        });
        rules = new DepositRules(store, getResources());
        rules.setOnFull(new Runnable() {
            @Override public void run() {
                learnedFull();
            }
        });
        session = CountSession.load(store);
        // Used after the first frame (renameBuiltInLines), by the first count and the first look-up:
        // made meanwhile.
        final Context app = getApplicationContext();
        new Thread(() -> {
            nameVersion(app);
            standIns(app);
        }, "stand-ins").start();
        stats = Stats.load(store);
        savedTotal = stats.totalCents();
        history = History.load(store);
        // The app ended in the middle of a reset or of its undo: the list is there, so that reset is
        // over. Its leftover would come back later as "Undo reset", on top of what was counted since.
        resetEnds = !session.isEmpty() && store.exists(UNDO_FILE);
        lookup = new ProductLookup();
        names = new SavedNames(store);
        ProductLookup.setPhoneOnly(phoneOnly());
        extra = ExtraSource.Loader.load();
        addon = Addon.Loader.load();
        addon.attach(this);

        totalView = (TextView) findViewById(R.id.total);
        breakdownView = (TextView) findViewById(R.id.breakdown);
        countView = (TextView) findViewById(R.id.count);
        hintView = (TextView) findViewById(R.id.hint);
        listView = (ListView) findViewById(R.id.list);
        torchButton = (Button) findViewById(R.id.torch);
        resetButton = (Button) findViewById(R.id.reset);
        shareButton = (Button) findViewById(R.id.share);
        sortButton = (Button) findViewById(R.id.sort);
        undoButton = (Button) findViewById(R.id.undo_last);
        undoButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                undoLast();
            }
        });
        Button typeButton = (Button) findViewById(R.id.type_code);
        withIcon(typeButton, R.drawable.ic_b_keyboard, getString(R.string.btn_type_code));
        typeButton.setContentDescription(getString(R.string.type_code_title));
        typeButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                typeCode(null);
            }
        });
        checkBanner = (TextView) findViewById(R.id.check_banner);
        checkBanner.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                setCheckOnly(false);
            }
        });
        checkBanner.setContentDescription(getString(R.string.check_banner));
        checkBanner.setVisibility(checkOnly ? View.VISIBLE : View.GONE);
        oldestFirst = "oldest".equals(String.valueOf(store.read(ORDER_FILE)).trim());
        sortButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                toggleOrder();
            }
        });
        shareButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                shareCount();
            }
        });
        TextView guideButton = findViewById(R.id.guide);
        withIcon(guideButton, R.drawable.ic_b_help, getString(R.string.btn_guide));
        tintIcon(guideButton, guideButton.getCurrentTextColor());
        withIcon(shareButton, R.drawable.ic_b_share, getString(R.string.share));
        withIcon(torchButton, R.drawable.ic_b_torch, getString(R.string.torch));

        adapter = new LineAdapter();
        listView.setAdapter(adapter);
        listView.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> parent, View v, int position, long id) {
                editLine(lineAt(position));
            }
        });
        // Holding a row opens the same menu: change name, deposit, remove, forget.
        listView.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override public boolean onItemLongClick(AdapterView<?> parent, View v, int position, long id) {
                editLine(lineAt(position));
                return true;
            }
        });

        findViewById(R.id.add8).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                addByHand(DepositRules.REUSABLE_SMALL);
            }
        });
        findViewById(R.id.add15).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                addByHand(DepositRules.REUSABLE);
            }
        });
        findViewById(R.id.add25).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                addByHand(DepositRules.SINGLE_USE);
            }
        });
        // Holding a deposit button opens the quick quantity picker (FEAT-009, 25.11.2026).
        quickQuantityOn(R.id.add8, DepositRules.REUSABLE_SMALL);
        quickQuantityOn(R.id.add15, DepositRules.REUSABLE);
        quickQuantityOn(R.id.add25, DepositRules.SINGLE_USE);
        findViewById(R.id.crate).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                showCrates();
            }
        });
        findViewById(R.id.guide).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                guideByHand();
            }
        });
        resetButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                resetOrUndo();
            }
        });
        torchButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (scanner != null) scanner.toggleTorch();
            }
        });

        findViewById(R.id.settings).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                showSettings();
            }
        });
        totalView.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                showAbout();
                return true;
            }
        });

        scanner = new BarcodeScanner(this, (TextureView) findViewById(R.id.preview), this);
        // The media volume, which the volume keys set in the app: the sounds are switched on by hand,
        // and on the notification volume a silenced phone swallowed them (the user's choice, 21.12.2026).
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        sounds = soundsOn();
        vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);

        refresh();
        // Only on a fresh start: a screen rebuilt after the app was ended gets the system's copy of
        // the first intent back, extras and all, and must not scan or check a second time.
        if (state == null) handleTestIntent(getIntent());
        if (state == null) takeShortcut(getIntent());
        listView.post(new Runnable() {   // after the first frame, the camera comes first
            @Override public void run() {
                if (isDestroyed()) return;
                boolean repaired = repairNames();
                if (renameBuiltInLines() || repaired) refresh();
                if (sounds) tone();
                // Three requests to the system, while the camera is just opening: off this thread.
                new Thread(() -> AppShortcuts.publish(MainActivity.this), "shortcuts").start();
            }
        });
        // By content, not by a missing current.json: leaving the app once wrote that file, and a first
        // start that ended at the notice before it lost the guide for good. Also in a screen that was
        // rebuilt (dark mode) before the guide came up; showHowTo writes its file when it opens.
        if (!store.exists(HOWTO_FILE) && session.isEmpty() && stats.isEmpty()) {
            howToPending = true; // shown once the camera question is out of the way, see onResume
        }
        if (state != null && state.getBoolean("reopen_settings")) {
            reopenSettings = true; // until they are open: from Light to Black the screen is rebuilt twice
            openLater(new Runnable() {
                @Override public void run() {
                    reopenSettings = false;
                    showSettings();
                }
            });
        }
        StartTiming.mark("created");
    }

    /**
     * A change of design or language rebuilds the screen; the old one lets go of what it holds.
     * Answers still on their way to it are dropped from then on (isDestroyed), so its stale lists
     * never overwrite what the new screen has saved since.
     */
    @Override protected void onDestroy() {
        if (tone != null) tone.release();
        extraPool.shutdownNow();
        super.onDestroy();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleTestIntent(intent);
        takeShortcut(intent);
    }

    /**
     * An app shortcut (AppShortcuts), also sent by any other app: it only opens. "Scan" is the
     * camera; "check a code" is the Settings button; "add crate" is the crate button, once nothing
     * else is open (openCrateAsked, from onResume). "Scan" and "add crate" end check only.
     */
    private void takeShortcut(Intent intent) {
        if (intent == null || pageCheck != null) return;
        String asked = AppShortcuts.request(intent.getAction(), intent.getFlags());
        crateAsked = AppShortcuts.CRATE.equals(asked);
        // Never under an open window: its buttons would still count.
        boolean check = AppShortcuts.checkAfter(asked, checkOnly);
        if (check != checkOnly && !windowOpen()) setCheckOnly(check);
    }

    /** The crate window asked for by the shortcut: after the first-start notes and open windows. */
    private void openCrateAsked() {
        showWhenFree(new Runnable() {
            @Override public void run() {
                if (!crateAsked) return;
                crateAsked = false;
                showCrates();
            }
        });
    }

    /**
     * The test way in (AndroidManifest.xml): an alias of this screen that only holders of the DUMP
     * permission may start, which adb has and an app on the phone cannot get on its own. Extras
     * sent to the screen itself, from the launcher or from another app, are ignored.
     */
    static final String TEST_ENTRY = "app.pfandcounter.TestEntry";

    /**
     * A way in for checking the app without holding a bottle in front of the lens:
     * adb shell am start -n app.pfandcounter/app.pfandcounter.TestEntry --es scan 4000000000006
     * (a build with its own id in app-id.local puts that id before the slash). Text that is not a
     * product number (a web address) goes the way a QR code from the camera goes: ProductCode
     * decides, exactly as for a real read.
     */
    private void handleTestIntent(Intent intent) {
        if (intent == null) return;
        android.content.ComponentName via = intent.getComponent();
        if (via == null || !TEST_ENTRY.equals(via.getClassName())) return;
        // …/app.pfandcounter.TestEntry --ez layout_check true: every language measured, results in logcat.
        if (intent.getBooleanExtra("layout_check", false)) {
            intent.removeExtra("layout_check");
            LayoutCheck.run(this, LANGUAGES);
        }
        // …/app.pfandcounter.TestEntry --ez page_check true: every window opened in every language.
        if (intent.getBooleanExtra("page_check", false)) {
            intent.removeExtra("page_check");
            // A run cut short (phone locked, app stopped) leaves a test language set; its progress
            // file still holds the language from before, so a new run gives that one back.
            String[] cut = readPageCheck(this);
            String was = cut != null ? cut[2] : AppCompatDelegate.getApplicationLocales().toLanguageTags();
            pageCheckNext(0, 0, was);
        }
        // …/app.pfandcounter.TestEntry --ez camera_problem true: the notice must go once frames arrive.
        if (intent.getBooleanExtra("camera_problem", false)) {
            intent.removeExtra("camera_problem");
            scanner.simulateProblem();
        }
        final String text = intent.getStringExtra("scan");
        if (text == null || text.isEmpty()) return;
        intent.removeExtra("scan");
        final String code = ProductCode.ofText(text);
        // Not at once: the intent arrives just before onResume, and onCode drops a read until then.
        listView.postDelayed(new Runnable() {
            @Override public void run() {
                if (code != null) onCode(code); else onOtherCode();
            }
        }, 300);
    }

    @Override protected void onResume() {
        super.onResume();
        StartTiming.resumed();
        resumed = true;
        leaving = false;
        front = new java.lang.ref.WeakReference<>(this);
        if (backupPending != null) {
            final java.util.Map<String, DepositRules.Rule> file = backupPending;
            backupPending = null;
            previewWhenFree(file);
        }
        if (historyPending) {
            historyPending = false;
            listView.post(new Runnable() {
                @Override public void run() {
                    if (mayShow() && openDialog == null) showHistory(history);
                }
            });
        }
        if (pageCheck != null) {
            listView.postDelayed(new Runnable() {
                @Override public void run() {
                    pageCheckRun();
                }
            }, 1000);
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            deviceStore().delete(CAMERA_DENIED_FILE);
            cameraBack(); // allowed in the phone's settings meanwhile
            scanner.start();
            firstStartNotesLater();
        } else if (!cameraAsked && !CAMERA_BLOCKED.equals(cameraDenied())) {
            // Once per app start: coming back from the question resumes the screen, and asking
            // again from here made the question flash up over and over after a "Don't allow".
            cameraAsked = true;
            askedFromNotice = false;
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQUEST_CAMERA);
        } else {
            cameraMissing();
            firstStartNotesLater();
        }
        if (crateAsked) openCrateAsked();   // after firstStartNotesLater, so its notes go first
    }

    @Override protected void onPause() {
        resumed = false;
        leaving = true;
        if (checking != null) {
            dropCheck();
            scanner.setPaused(false);
        }
        saveCount(); // written only when it changed since the last save (F-029)
        rules.saveIfNeeded();
        names.saveIfNeeded();
        scanner.stop();
        leftOpen = openDialog;
        if (openDialog != null && openDialog.isShowing()) openDialog.dismiss();
        openDialog = null;
        // Left before Settings came back: a rebuild hours later (dark mode) must not open them.
        if (!isChangingConfigurations()) reopenSettings = false;
        super.onPause();
    }

    /** The barcode being looked up is let go: its late answer is dropped, the next scan asks afresh. */
    private void dropCheck() {
        checking = null; // the late answer is dropped
        checkTicket++;
        resetHint.run();
    }

    /**
     * The window that was open when the app was left. Its dismiss listener runs only later, and when
     * the screen comes straight back (the Quick Settings tile over the app) after onResume: the page
     * it leads back to then opened over the camera.
     */
    private DialogInterface leftOpen;

    /** Closing `d` leads back to the page it came from, unless the app was left. */
    private void backTo(DialogInterface d, Runnable page) {
        if (d != leftOpen && !isFinishing() && !isDestroyed()) openLater(page);
    }

    /** Left before the crate window came: a later return from the recent apps must not open it. */
    @Override protected void onStop() {
        crateAsked = false;
        super.onStop();
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code != REQUEST_CAMERA) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            deviceStore().delete(CAMERA_DENIED_FILE);
            cameraBack();
            scanner.start();
        } else if (results.length == 0) {
            cameraMissing(); // a second tap while the question is on its way: the real answer follows
        } else {
            boolean fromNotice = askedFromNotice;
            askedFromNotice = false;
            // A "No" this fast came from the system, not from a person: it showed no question.
            boolean noQuestion = fromNotice
                    && android.os.SystemClock.uptimeMillis() - cameraAskedAt < NO_QUESTION_MS;
            // A second "Don't allow" is final: the system then shows no question any more
            // (and no rationale). From then on only the phone's settings can allow it.
            boolean noMoreQuestions = noQuestion || (cameraDenied() != null
                    && !shouldShowRequestPermissionRationale(Manifest.permission.CAMERA));
            deviceStore().write(CAMERA_DENIED_FILE, noMoreQuestions ? CAMERA_BLOCKED : "denied");
            if (noQuestion) openAppSettings();
            cameraMissing(); // the first-start notes follow in onResume, which comes next
        }
    }

    /** The "could not save" notice, once per app run: a full disk would otherwise speak at every scan. */
    private static boolean saveFailShown;

    /** Store.setOnWriteFailed: the file on disk keeps the last state that was saved. */
    private void saveFailed() {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                if (saveFailShown || isDestroyed()) return;
                saveFailShown = true;
                Toast.makeText(MainActivity.this, R.string.save_failed, Toast.LENGTH_SHORT).show();
            }
        });
    }

    /**
     * DepositRules.setOnFull: MAX_LEARNED barcodes are learned, so a new one is not learned
     * (CodeRabbit on 1.3, finding 1). Said every time, since each such scan asks again. Whether it
     * is counted depends on the choice (not for "no deposit"), so the notice does not say.
     */
    private void learnedFull() {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                if (isDestroyed()) return;
                Toast.makeText(MainActivity.this, getString(R.string.learned_full, DepositRules.MAX_LEARNED),
                        Toast.LENGTH_LONG).show();
            }
        });
    }

    /** Whether the camera was asked for in this app run; static, so a rebuilt screen does not ask again. */
    private static boolean cameraAsked;
    /**
     * "denied" after a refusal, CAMERA_BLOCKED once the system seems not to ask any more; gone when
     * allowed. Only a hint (the phone's settings can change it unseen), so a tap on the notice
     * still asks, and it lives where backups do not reach: a new phone starts without it.
     */
    private static final String CAMERA_DENIED_FILE = "camera.denied";
    private static final String CAMERA_BLOCKED = "blocked";
    /** A refusal faster than this came without a question on screen; nobody taps that fast. */
    private static final long NO_QUESTION_MS = 500;
    /** True while the notice about the missing camera permission is up. */
    private boolean cameraMissingShown;
    /** The last question came from a tap on the notice, at cameraAskedAt (uptime). */
    private boolean askedFromNotice;
    private long cameraAskedAt;
    private Store deviceStore;

    /** Files of this phone only, left out of backups (getNoBackupFilesDir). */
    private Store deviceStore() {
        if (deviceStore == null) deviceStore = new Store(getNoBackupFilesDir());
        return deviceStore;
    }

    private String cameraDenied() {
        String s = deviceStore().read(CAMERA_DENIED_FILE);
        return s == null ? null : s.trim();
    }

    private void openAppSettings() {
        try {
            startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.fromParts("package", getPackageName(), null)));
        } catch (android.content.ActivityNotFoundException e) {
            android.util.Log.w(Store.TAG, Store.failure("no settings page for the app", e));
        }
    }

    /**
     * No camera: the notice instead of the aiming line. A tap on it asks again; when the system
     * answers "no" at once without showing the question, the app's page in the phone's settings
     * opens instead. Counting by hand works as before.
     */
    private void cameraMissing() {
        cameraMissingShown = true;
        hintView.removeCallbacks(resetHint);
        hintView.setText(getString(R.string.camera_needed) + "\n" + getString(R.string.camera_tap));
        findViewById(R.id.aim_line).setVisibility(View.GONE);
        torchButton.setVisibility(View.GONE);
        hintView.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                cameraAsked = true;
                askedFromNotice = true;
                cameraAskedAt = android.os.SystemClock.uptimeMillis();
                requestPermissions(new String[]{Manifest.permission.CAMERA}, REQUEST_CAMERA);
            }
        });
    }

    /** The camera is allowed (again): the notice goes, the aiming line and the torch come back. */
    private void cameraBack() {
        if (!cameraMissingShown) return;
        cameraMissingShown = false;
        hintView.setOnClickListener(null);
        hintView.setClickable(false);
        hintView.setText(R.string.aim_hint);
        findViewById(R.id.aim_line).setVisibility(View.VISIBLE);
        // Known from an earlier open; otherwise onTorchKnown shows it once the camera has opened.
        if (scanner.isTorchAvailable()) torchButton.setVisibility(View.VISIBLE);
    }

    /** Set once the user has ticked that the app can make mistakes; until then the notice comes back. */
    private static final String DISCLAIMER_FILE = "mistakes.understood";
    /** Ticked in this run: with full storage the file cannot say so, and the notice came back for ever. */
    private static boolean understoodNow;

    /**
     * What a first start shows, one after the other and only once the camera question is answered
     * (it would close them): the notice that the app can be wrong, then the short guide.
     */
    private void firstStartNotesLater() {
        openLater(new Runnable() {
            @Override public void run() {
                if (openDialog != null && openDialog.isShowing()) return;
                if (!understoodNow && !store.exists(DISCLAIMER_FILE)) {
                    showDisclaimer();
                } else if (howToPending) {
                    howToPending = false;
                    showHowTo();
                }
            }
        });
    }

    /**
     * The app estimates; the machine decides. Shown at every start until the box is ticked and
     * confirmed, and it cannot be tapped away.
     */
    private void showDisclaimer() {
        scanner.setPaused(true);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        final android.widget.CheckBox understood = new android.widget.CheckBox(this);
        understood.setText(R.string.disclaimer_check);
        understood.setTextColor(getColor(R.color.text));
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(pad, 0, pad, 0);
        wrap.addView(dialogText(getString(R.string.disclaimer_body)));
        wrap.addView(understood);
        final AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.disclaimer_title)
                .setView(scrolling(wrap))
                .setCancelable(false)
                .setPositiveButton(R.string.disclaimer_ok, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        understoodNow = true;
                        store.write(DISCLAIMER_FILE, "1");
                        firstStartNotesLater();
                    }
                })
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        if (openDialog == d) openDialog = null;
                        scanner.setPaused(false);
                    }
                })
                .create();
        dialog.setCanceledOnTouchOutside(false);
        openDialog = dialog;
        dialog.show();
        final Button ok = dialog.getButton(DialogInterface.BUTTON_POSITIVE);
        ok.setEnabled(false);
        understood.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean checked) {
                ok.setEnabled(checked);
            }
        });
    }

    // --- scanning ----------------------------------------------------------

    /** A barcode from the camera (or the test way in, which stands in for it). */
    @Override public void onCode(String code) {
        // Read just as the app was left, or behind a window open or about to open: not counted unseen (F-005).
        // Nor while another barcode is being looked up (a window closed meanwhile starts the camera
        // again): an unknown one took the first one's place, and that bottle was never asked about.
        if (!mayShow() || windowOpen() || opening > 0 || crateAsked || checking != null) {
            scanner.forgetLastCode(); // the same bottle can be read again on return
            return;
        }
        countCode(code, true);
    }

    /**
     * One barcode, read or typed: the same way for both from here on. `fromCamera` goes along to
     * the count, so the statistics book this one read as scanned or by hand; earlier and later
     * counts of the same barcode keep their own (F-010, 19.11.2026: a remembered "typed" barcode
     * used to turn every later −, + or new deposit on it into "by hand").
     */
    private void countCode(String code, boolean fromCamera) {
        if (!mayShow()) return;
        if (checkOnly) {   // only report: no line, no statistics, no lesson (FEAT-008)
            checkCode(code);
            return;
        }
        DepositRules.Rule rule = rules.lookup(code);
        if (rule == null) {
            checkThenAsk(code, fromCamera);
            return;
        }
        if (rule.cents == DepositRules.NONE) {
            // Taught as "no deposit": say so instead of adding a worthless line — but offer the
            // way back, because such a barcode never gets a row whose menu could undo it.
            showNoDeposit(code, hasName(rule.name) ? rule.name : null, fromCamera);
            return;
        }
        String origin = rules.isLearned(code) ? CountSession.LEARNED : CountSession.LIST;
        // A name the user gave (or learned before) wins over whatever the online lookup says.
        if (rules.isLearned(code) && hasName(rule.name)) {
            // Still a use of its saved name, so the least recently used go first, not the ones
            // scanned every week (19.11.2026, F-019); written when the app is left.
            names.touch(code);
            add(code, rule.name, rule.cents, 1, rule.crate, origin, fromCamera);
            return;
        }
        // A stand-in learned before (another language's "Unknown product") is no name: add() shows
        // today's stand-in until the lookup brings the real one.
        String cached = lookup.cached(code);
        if (cached == null && DepositRules.otherForm(code) != null) {
            cached = lookup.cached(DepositRules.otherForm(code));
        }
        // A name kept on the phone shows at once, also without internet; one the user typed wins
        // over the online answer (18.11.2026).
        SavedNames.Entry saved = names.get(code);
        String name = saved != null && saved.typed ? saved.name : cached != null ? cached
                : saved != null ? saved.name : hasName(rule.name) ? rule.name : null;
        add(code, name, rule.cents, 1, rule.crate, origin, fromCamera);
        fetchNameLater(code);
    }

    /**
     * A real name: not empty, and not a stand-in the app gives in any of its languages ("Unknown
     * product", or "Crate" for a crate without a name of its own).
     */
    private boolean hasName(String name) {
        return name != null && !name.trim().isEmpty() && !isPlaceholder(name) && !isCrateStandIn(name);
    }

    /** "Unknown product" and "Crate" in every language the app speaks; see standIns. */
    private static volatile Set<String> placeholders, crateNames;

    private boolean isPlaceholder(String name) {
        standIns(this);
        return name != null && placeholders.contains(name.trim());
    }

    private boolean isCrateStandIn(String name) {
        standIns(this);
        return name != null && crateNames.contains(name.trim());
    }

    /** Fills both sets once per run, in one pass: each language needs resources of its own. Any thread. */
    private static void standIns(Context ctx) {
        if (crateNames != null) return;
        synchronized (MainActivity.class) {
            if (crateNames != null) return;
            Set<String> unknown = new HashSet<String>(), crates = new HashSet<String>();
            unknown.add(ctx.getString(R.string.unknown_product));
            crates.add(ctx.getString(R.string.crate_name));
            for (String tag : LANGUAGES) {
                Context c = inLanguage(ctx, tag);
                unknown.add(c.getString(R.string.unknown_product));
                crates.add(c.getString(R.string.crate_name));
            }
            placeholders = unknown;
            crateNames = crates; // last: whoever sees it sees both
        }
    }

    /** What a line or learned entry without a name of its own is called today. */
    private String standIn(boolean crate) {
        return getString(crate ? R.string.crate_name : R.string.unknown_product);
    }

    /** `ctx` with its texts in the language `tag`. */
    private static Context inLanguage(Context ctx, String tag) {
        android.content.res.Configuration c = new android.content.res.Configuration(
                ctx.getResources().getConfiguration());
        c.setLocales(LocaleList.forLanguageTags(tag));
        return ctx.createConfigurationContext(c);
    }

    /**
     * What a learned entry keeps as its name: the stand-in is stored as no name, so it shows in
     * the language of the day and a real name from the lookup still replaces it later.
     */
    private String nameToLearn(String name) {
        return hasName(name) ? name : "";
    }

    /** What is learned for `code` right now, for "Undo last" to go back to (F-012, 19.11.2026). */
    private LastCount.Learned lessonBefore(String code) {
        DepositRules.Rule r = rules.isLearned(code) ? rules.lookup(code) : null;
        return r == null ? new LastCount.Learned(code, false, 0, null, false)
                : new LastCount.Learned(code, true, r.cents, r.name, r.crate, r.origin);
    }

    /**
     * The count add() just made came with a lesson: "Undo last" then forgets it again, or puts
     * back what was learned before, so the next scan asks again (decided 19.11.2026). A
     * lesson that changed nothing (the same amount, kind and name again) is left out.
     */
    private void lessonWithCount(LastCount.Learned before) {
        DepositRules.Rule now = rules.lookup(before.code);
        if (before.had && now != null && now.cents == before.cents && now.crate == before.crate
                && String.valueOf(now.name).equals(String.valueOf(before.name))) {
            return;
        }
        lastCount.learned(before);
    }

    /**
     * A QR code with a web address, a batch code: not a product number, so nothing is looked up
     * and nothing is counted. Only the aiming line says so, and the camera keeps looking.
     */
    @Override public void onOtherCode() {
        if (checking != null || (openDialog != null && openDialog.isShowing())) return;
        // Said once per notice, not for every frame the camera sees the same QR code.
        if (!getString(R.string.other_code).contentEquals(hintView.getText())) speak(getString(R.string.other_code));
        hintView.setText(R.string.other_code);
        hintView.removeCallbacks(resetHint);
        hintView.postDelayed(resetHint, 2500);
    }

    /** Set by a camera problem, cleared by the first frame after it; resetHint keeps the notice. */
    private boolean cameraProblem;

    @Override public void onProblem(int reason) {
        cameraProblem = true;
        hintView.setText(getString(R.string.camera_failed));
        torchButton.setVisibility(View.GONE);
        Toast.makeText(this, problemText(reason), Toast.LENGTH_SHORT).show();
    }

    private static int problemText(int reason) {
        switch (reason) {
            case BarcodeScanner.CAM_NONE: return R.string.camera_none;
            case BarcodeScanner.CAM_BUSY: return R.string.camera_busy;
            case BarcodeScanner.CAM_DISABLED: return R.string.camera_disabled;
            case BarcodeScanner.CAM_PERMISSION: return R.string.camera_permission;
            case BarcodeScanner.CAM_PREVIEW: return R.string.camera_preview;
            default: return R.string.camera_error;
        }
    }

    @Override public void onTorchKnown(boolean available) {
        if (cameraMissingShown || cameraProblem) return;
        torchButton.setVisibility(available ? View.VISIBLE : View.GONE);
    }

    /** Camera thread: an unknown code must agree in three frames, a known one in two. */
    @Override public boolean isKnown(String code) {
        return rules.lookup(code) != null;
    }

    @Override public void onCameraBack() {
        cameraProblem = false;
        // Only take back what onProblem put there; a scan notice or "checking" stays.
        if (getString(R.string.camera_failed).contentEquals(hintView.getText())) {
            hintView.setText(R.string.aim_hint);
        }
        if (scanner.isTorchAvailable()) torchButton.setVisibility(View.VISIBLE);
    }

    // --- check only mode (FEAT-008) ------------------------------------------

    /** Switches check only mode on or off; the banner shows it and one tap on it ends it. */
    private void setCheckOnly(boolean on) {
        if (on && checking != null) {   // asked before the switch: it would still count
            dropCheck();
            if (!windowOpen()) scanner.setPaused(false);
        }
        checkOnly = on;
        checkBanner.setVisibility(on ? View.VISIBLE : View.GONE);
        if (!on) Toast.makeText(this, R.string.check_off, Toast.LENGTH_SHORT).show();
        speak(getString(on ? R.string.check_banner : R.string.check_off));
    }

    /** Pressed a counting button while check only is on: nothing is added, the notice says why. */
    private boolean blockedByCheck() {
        if (!checkOnly) return false;
        Toast.makeText(this, R.string.check_blocked, Toast.LENGTH_SHORT).show();
        return true;
    }

    /**
     * What the app knows about a barcode, nothing more: no online lookup, no saved name touched,
     * no row, no statistics, nothing learned (25.11.2026). A name kept on the phone is only read.
     */
    private void checkCode(String code) {
        DepositRules.Rule rule = rules.lookup(code);
        SavedNames.Entry saved = names.get(code);
        String cached = lookup.cached(code);
        String name = saved != null ? saved.name : rule != null && hasName(rule.name) ? rule.name : cached;
        if (!hasName(name)) name = null;
        showCheckResult(code, rule, name);
    }

    /** The answer window of check only mode; `rule` is null for a barcode the app does not know. */
    private void showCheckResult(final String code, DepositRules.Rule rule, String name) {
        if (openDialog != null && openDialog.isShowing()) return;
        if (!mayShow()) return;
        scanner.setPaused(true);
        StringBuilder text = new StringBuilder(shownForDialog(code, name)).append("\n\n");
        if (rule == null) {
            text.append(getString(R.string.check_unknown));
        } else {
            text.append(rule.cents == DepositRules.NONE ? getString(R.string.check_none)
                    : getString(R.string.check_deposit_fmt, money(rule.cents)));
            if (rule.crate) text.append(" · ").append(getString(R.string.crate_name));
            text.append("\n").append(getString(rule.learned ? R.string.check_origin_learned
                    : R.string.check_origin_list));
        }
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.check_title)
                .setMessage(text.toString())
                .setPositiveButton(R.string.ok, null)
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        if (openDialog == d) openDialog = null;
                        scanner.setPaused(false);
                        scanner.counted(code); // still in view it opened this window again at once
                    }
                });
        if (rule == null) {   // a look-up in the browser changes nothing in the app
            builder.setNeutralButton(R.string.off_open, new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    openOnFoodFacts(code);
                }
            });
        }
        AlertDialog dialog = builder.create();
        openDialog = dialog;
        dialog.show();
    }

    // --- copy / look up a barcode (FEAT-004) -----------------------------------

    /** Puts the barcode on the clipboard; nothing leaves the phone. */
    private void copyBarcode(String code) {
        android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm == null) return;
        cm.setPrimaryClip(android.content.ClipData.newPlainText("barcode", code));
        Toast.makeText(this, R.string.barcode_copied, Toast.LENGTH_SHORT).show();
    }

    /**
     * Hands the product page on Open Food Facts to the browser. Only on the user's tap; the app
     * itself sends nothing (25.11.2026). `code` is digits only (ProductCode), so the address is safe.
     */
    private void openOnFoodFacts(String code) {
        android.net.Uri uri = android.net.Uri.parse("https://world.openfoodfacts.org/product/" + android.net.Uri.encode(code));
        openOutside(new Intent(Intent.ACTION_VIEW, uri), R.string.no_browser);
    }

    /**
     * An unknown barcode: ask Open Food Facts first. Gummy bears and tuna are clearly not a
     * drink — those get a short notice instead of the deposit question (DrinkCheck). The answer
     * takes a fraction of a second; without internet the question comes after CHECK_WAIT_MS.
     */
    private void checkThenAsk(final String code, final boolean fromCamera) {
        if (openDialog != null && openDialog.isShowing()) return;
        if (code.equals(checking)) return;
        // "Only on this phone": the extra source is not asked either (18.11.2026).
        if (extra != null && !extraStuck && !ProductLookup.phoneOnly() && !extraAsked.contains(code)
                && !rules.mustAsk(code)) {
            askExtraFirst(code, fromCamera);
            return;
        }
        ProductLookup.Info known = lookup.cachedInfo(code);
        if (known != null) {
            decide(code, known, fromCamera);
            return;
        }
        // Nothing to wait for: the question comes at once. A saved name needs no further request,
        // even without a deposit rule (C-015); an answer already here still tells "not a drink".
        if (ProductLookup.phoneOnly() || !names.needsLookup(code)) {
            feedback(UNKNOWN);
            askAboutNewCode(code, fromCamera);
            return;
        }
        checking = code;
        final int ticket = ++checkTicket;
        scanner.setPaused(true);
        hintView.removeCallbacks(resetHint);
        hintView.setText(R.string.checking);
        speak(getString(R.string.checking));
        final Runnable giveUp = new Runnable() {
            @Override public void run() {
                if (ticket != checkTicket || !code.equals(checking)) return;
                // Mostly without an answer; one that comes while a window keeps the question waiting is used.
                checked(ticket, () -> decide(code, lookup.cachedInfo(code), fromCamera));
            }
        };
        hintView.postDelayed(giveUp, CHECK_WAIT_MS);
        rules.prepareMakerHint();
        lookup.lookupInfo(code, new ProductLookup.InfoCallback() {
            @Override public void onInfo(String forCode, ProductLookup.Info info) {
                if (ticket != checkTicket || !code.equals(checking)) return; // gave up waiting, or the app was left
                hintView.removeCallbacks(giveUp);
                checked(ticket, () -> decide(code, info, fromCamera));
            }
        });
    }

    /**
     * The check of `ticket` is over, `next` goes on from there: at once, or as soon as the window is
     * closed that the user opened while "Checking" showed. The question used to be dropped behind
     * it, and the bottle was missing without a word. Until then the check counts as running, so no
     * other read comes in between; leaving the app ends it (dropCheck).
     */
    private void checked(final int ticket, final Runnable next) {
        if (ticket != checkTicket) return;
        if (windowOpen() || opening > 0) {
            hintView.postDelayed(() -> checked(ticket, next), 200);
            return;
        }
        checking = null;
        checkTicket++;
        resetHint.run(); // the camera notice stays up while the camera is not allowed
        next.run();
    }

    /**
     * The extra source (see ExtraSource) answers before Open Food Facts. A clear amount is counted
     * and remembered like a list entry; no answer goes on to the usual lookup. Asked once per
     * barcode and app run, so a source out of reach costs one wait, not one per scan.
     */
    private void askExtraFirst(final String code, final boolean fromCamera) {
        android.util.Log.i(Store.TAG, "extra source asked");
        checking = code;
        final int ticket = ++checkTicket;
        scanner.setPaused(true);
        hintView.removeCallbacks(resetHint);
        hintView.setText(R.string.checking);
        speak(getString(R.string.checking));
        // Its own time limits do not cover everything (a name look-up without an answer has none):
        // the camera must not wait for it longer than this.
        final Runnable giveUp = new Runnable() {
            @Override public void run() {
                if (ticket != checkTicket || !code.equals(checking)) return;
                extraStuck = true;
                extraAsked.add(code);
                checked(ticket, () -> checkThenAsk(code, fromCamera));
            }
        };
        hintView.postDelayed(giveUp, EXTRA_WAIT_MS);
        // Needed whatever the source says, for the name or for the question: asked at the same time.
        // The answer waits in the cache, or whoever asks next joins the request (26.12.2026).
        if (names.needsLookup(code)) lookup.lookup(code, (forCode, name) -> { });
        extraPool.execute(new Runnable() {
            @Override public void run() {
                ExtraSource.Answer a = null;
                final boolean asked = !ProductLookup.phoneOnly(); // may be on by now
                try {
                    if (asked) a = extra.ask(code);
                } catch (Exception | StackOverflowError e) {
                    android.util.Log.w(Store.TAG, Store.failure("extra source failed", e));
                }
                final ExtraSource.Answer answer = a;
                listView.post(new Runnable() {
                    @Override public void run() {
                        extraStuck = false;
                        hintView.removeCallbacks(giveUp);
                        boolean stale = ticket != checkTicket || !code.equals(checking);
                        // An answer nobody waited for any more (the app was left) may be asked for again.
                        if (asked && (!stale || answer == null)) extraAsked.add(code);
                        if (stale) return;
                        if (answer != null && (answer.cents == DepositRules.REUSABLE_SMALL
                                || answer.cents == DepositRules.REUSABLE || answer.cents == DepositRules.SINGLE_USE)) {
                            android.util.Log.i(Store.TAG, "extra source: " + answer.cents + " cents");
                            dropCheck();
                            if (windowOpen() || opening > 0) countedBehind = code;
                            // A window opened meanwhile keeps the camera off until it closes (21.12.2026).
                            if (!windowOpen()) scanner.setPaused(false);
                            // A lesson from the extra source is undone like one from the question:
                            // the code stays in extraAsked, so the next scan asks the person (F-012, 19.11.2026).
                            LastCount.Learned was = lessonBefore(code);
                            // Learned with the name, which from then on wins: not over one the user typed.
                            SavedNames.Entry own = names.get(code);
                            String name = own != null && own.typed ? own.name : answer.name;
                            rules.learn(code, answer.cents, nameToLearn(name), false, DepositRules.ORIGIN_SOURCE);
                            add(code, hasName(name) ? name : null, answer.cents, 1, false,
                                    CountSession.LEARNED, fromCamera);
                            scanner.counted(code); // it is known now: still in view it would count again at once
                            lessonWithCount(was);
                            fetchNameLater(code);
                        } else {
                            android.util.Log.i(Store.TAG, "extra source: no answer");
                            checked(ticket, () -> checkThenAsk(code, fromCamera));
                        }
                    }
                });
            }
        });
    }

    private void decide(String code, ProductLookup.Info info, boolean fromCamera) {
        if (info != null && info.clearlyNotADrink()) {
            showNotADrink(code, info, fromCamera);
        } else if (info != null && SyrupCheck.isSyrup(info.name, info.categories)) {
            showSyrup(code, info, fromCamera);
        } else {
            feedback(UNKNOWN);
            askAboutNewCode(code, fromCamera);
        }
    }

    private void showNotADrink(String code, ProductLookup.Info info, boolean fromCamera) {
        String group = DrinkCheck.describe(info.categories);
        String why = group != null ? getString(R.string.not_a_drink_fmt, info.source.label, group)
                : getString(R.string.not_a_drink_plain, info.source.label);
        showNoDeposit(code, info, getString(R.string.not_a_drink_title), why, fromCamera);
    }

    /** A drink syrup is not ready to drink, so there is no deposit on it (SyrupCheck). */
    private void showSyrup(String code, ProductLookup.Info info, boolean fromCamera) {
        showNoDeposit(code, info, getString(R.string.syrup_title), getString(R.string.syrup_why), fromCamera);
    }

    /** Nothing is added and nothing is learned — but the deposit question is one tap away. */
    private void showNoDeposit(final String code, ProductLookup.Info info, String title, String why,
                               final boolean fromCamera) {
        feedback(NO_DEPOSIT);
        if (openDialog != null && openDialog.isShowing()) return;
        if (!mayShow()) return;
        scanner.setPaused(true);
        String shown = shownForDialog(code, info.name);
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(title)
                .setMessage(shown + "\n\n" + why)
                .setPositiveButton(R.string.ok, null)
                .setNegativeButton(R.string.set_deposit_anyway, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        openLater(new Runnable() {
                            @Override public void run() {
                                askAboutNewCode(code, fromCamera);
                            }
                        });
                    }
                })
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        if (openDialog == d) openDialog = null;
                        scanner.setPaused(false);
                        scanner.counted(code); // still in view it opened this window again at once
                    }
                })
                .create();
        openDialog = dialog;
        dialog.show();
    }

    private void askAboutNewCode(final String code, final boolean fromCamera) {
        if (openDialog != null && openDialog.isShowing()) return;
        if (!mayShow()) return;   // a lookup answering after the app was left asks nothing (F-005)
        scanner.setPaused(true);

        final View content = LayoutInflater.from(this).inflate(R.layout.dialog_new, null);
        final TextView nameView = (TextView) content.findViewById(R.id.dlg_name);
        final EditText ownName = (EditText) content.findViewById(R.id.dlg_name_edit);
        final View ownNameBox = content.findViewById(R.id.dlg_name_box);
        // Two buttons under two fingers, or a double tap: the first one counts.
        final boolean[] tapped = {false};
        final boolean[] answered = {false};
        ((TextView) content.findViewById(R.id.dlg_code)).setText(code);
        wireBarcodeLinks(content, code);
        // Taught before under a name of the user's own: offer it again for correcting.
        final DepositRules.Rule before = rules.isLearned(code) ? rules.lookup(code) : null;
        if (before != null && hasName(before.name)) ownName.setText(before.name);

        final ProductLookup.Info known = lookup.cachedInfo(code);
        // A name kept on the phone (SavedNames) shows at once instead of "Looking up…"; one the
        // user typed wins over the online answer (18.11.2026).
        final SavedNames.Entry saved = names.get(code);
        if (saved != null) {
            nameView.setText(saved.name);
            names.touch(code);
        } else if (known != null && known.name != null) {
            nameView.setText(known.name);
            names.remember(code, known.name, false);
        } else if (ProductLookup.phoneOnly()) {   // no lookup will come: no waiting either
            nameView.setText(R.string.no_name);
            ownNameBox.setVisibility(View.VISIBLE);
        } else {
            nameView.setText(R.string.looking_up);
            nameView.postDelayed(new Runnable() {
                @Override public void run() {
                    if (getString(R.string.looking_up).contentEquals(nameView.getText())) {
                        nameView.setText(R.string.no_name);
                        ownNameBox.setVisibility(View.VISIBLE);
                    }
                }
            }, 5000);
            // Looked up before without a name: nothing more will come, so no waiting.
            if (known != null) nameView.setText(R.string.no_name);
            if (known != null || ownName.length() > 0) ownNameBox.setVisibility(View.VISIBLE);
        }

        final AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.new_code_title)
                .setView(content)
                .setNegativeButton(R.string.skip_once, null)
                // Same as skipping, said for the case where the digits do not match the label.
                .setNeutralButton(R.string.scan_again, null)
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        if (openDialog == d) openDialog = null;
                        scanner.setPaused(false);
                        // Answered: the bottle still in front of the lens is that count, not a new one.
                        if (answered[0]) scanner.counted(code);
                        else scanner.forgetLastCode();
                    }
                })
                .create();
        // Only what the user could see and changed is a name of the user's own: the field is hidden
        // while a saved name stands above it, and holds the learned name for correcting.
        final java.util.function.Supplier<String> ownText = () -> {
            if (ownNameBox.getVisibility() != View.VISIBLE) return "";
            String typed = SavedNames.cutName(ownName.getText().toString());
            if (!typed.isEmpty() && (before == null || !typed.equals(before.name))) names.remember(code, typed, true);
            return typed;
        };

        View.OnClickListener choose = new View.OnClickListener() {
            @Override public void onClick(View v) {
                int cents = v.getId() == R.id.dlg_8 ? DepositRules.REUSABLE_SMALL
                        : v.getId() == R.id.dlg_15 ? DepositRules.REUSABLE
                        : v.getId() == R.id.dlg_25 ? DepositRules.SINGLE_USE
                        : DepositRules.NONE;
                if (tapped[0]) return;
                tapped[0] = true;
                answered[0] = true;
                String name = nameView.getText().toString();
                String typed = ownText.get();
                if (!typed.isEmpty()) {
                    name = typed;
                } else if (name.equals(getString(R.string.looking_up)) || name.equals(getString(R.string.no_name))) {
                    name = getString(R.string.unknown_product);
                }
                LastCount.Learned was = lessonBefore(code);
                rules.learn(code, cents, nameToLearn(name), false, DepositRules.ORIGIN_TAPPED);
                if (cents == DepositRules.NONE) {
                    Toast.makeText(MainActivity.this, R.string.no_deposit_toast, Toast.LENGTH_SHORT).show();
                } else {
                    // a stand-in follows the language
                    add(code, hasName(name) ? name : null, cents, 1, false, CountSession.LEARNED, fromCamera);
                    lessonWithCount(was);
                }
                if (openDialog != null) openDialog.dismiss();
            }
        };
        content.findViewById(R.id.dlg_8).setOnClickListener(choose);
        content.findViewById(R.id.dlg_15).setOnClickListener(choose);
        content.findViewById(R.id.dlg_25).setOnClickListener(choose);
        content.findViewById(R.id.dlg_0).setOnClickListener(choose);
        // A crate with its own label: learned as a crate, counted apart from the bottles.
        final int crateCents = CrateSheet.crateValue(store);
        Button crateChoice = (Button) content.findViewById(R.id.dlg_crate);
        crateChoice.setText(getString(R.string.d_crate_fmt, money(crateCents)));
        crateChoice.setEnabled(crateCents > 0);
        crateChoice.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (tapped[0]) return;
                tapped[0] = true;
                answered[0] = true;
                String name = nameView.getText().toString();
                String typed = ownText.get();
                if (!typed.isEmpty()) {
                    name = typed;
                } else if (name.equals(getString(R.string.looking_up)) || name.equals(getString(R.string.no_name))) {
                    name = null; // add() shows "Crate" in today's language; the lookup may still name it
                }
                LastCount.Learned was = lessonBefore(code);
                rules.learn(code, crateCents, nameToLearn(name), true, DepositRules.ORIGIN_TAPPED);
                add(code, name, crateCents, 1, true, CountSession.LEARNED, fromCamera);
                lessonWithCount(was);
                if (openDialog != null) openDialog.dismiss();
            }
        });

        // Two digits away from a known barcode: offer that one, the camera may have misread.
        final String near = rules.similar(code);
        if (near != null) {
            DepositRules.Rule nearRule = rules.lookup(near);
            TextView similar = (TextView) content.findViewById(R.id.dlg_similar);
            String nearName = nearRule != null && hasName(nearRule.name) ? nearRule.name
                    : getString(R.string.unknown_product);
            similar.setText(getString(R.string.similar_fmt, nearName, near));
            // Keep the digits available for visual comparison only (C-029).
            String spokenName = ProductName.spoken(nearName, getString(R.string.unknown_product));
            similar.setContentDescription(getString(R.string.say_similar, spokenName));
            similar.setVisibility(View.VISIBLE);
            View use = content.findViewById(R.id.dlg_similar_use);
            use.setVisibility(View.VISIBLE);
            use.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (tapped[0]) return;
                    tapped[0] = true;
                    if (openDialog != null) openDialog.dismiss();
                    openLater(new Runnable() {
                        @Override public void run() {
                            // The neighbour of a typed barcode was chosen by hand as well (18.11.2026).
                            countCode(near, fromCamera);
                            scanner.counted(near);
                        }
                    });
                }
            });
        }

        // "Help me decide" swaps the four buttons for the picture questions — in the same
        // window, because a window opened from a window blocked the input before (see openLater).
        final View choices = content.findViewById(R.id.dlg_choices);
        final LinearLayout guideHost = (LinearLayout) content.findViewById(R.id.dlg_guide);
        final DepositGuide guide = new DepositGuide(this, guideHost, new DepositGuide.Listener() {
            @Override public void onChosen(int cents) {
                int id = cents == DepositRules.REUSABLE_SMALL ? R.id.dlg_8
                        : cents == DepositRules.REUSABLE ? R.id.dlg_15
                        : cents == DepositRules.SINGLE_USE ? R.id.dlg_25 : R.id.dlg_0;
                content.findViewById(id).performClick();
            }
            @Override public void onLeave() {
                guideHost.setVisibility(View.GONE);
                choices.setVisibility(View.VISIBLE);
            }
        });
        content.findViewById(R.id.dlg_help).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                scrollToTop(choices); // the questions take their place
                choices.setVisibility(View.GONE);
                guideHost.setVisibility(View.VISIBLE);
                // A recognised dairy jar skips "what is it made of" (showJar sets the tag).
                guide.start(v.getTag() == DepositGuide.JAR ? DepositGuide.JAR : DepositGuide.ROOT);
            }
        });

        openDialog = dialog;
        dialog.show();

        withIcon((TextView) content.findViewById(R.id.dlg_help), R.drawable.ic_b_help, getString(R.string.g_open));
        addon.onCodeDialog(dialog, content, code, known);
        // The dialog also opens directly, without checkThenAsk (C-015).
        if (known == null && names.needsLookup(code)) {
            lookup.lookupInfo(code, new ProductLookup.InfoCallback() {
                @Override public void onInfo(String forCode, ProductLookup.Info info) {
                    if (isDestroyed()) return;
                    String name = names.rememberAnswer(code, info == null ? null : info.name);
                    // Answered before the name came: the row and the learned entry still get it. Before
                    // the look at the window, which is open for a moment longer after the tap on a button.
                    if (name != null) nameArrived(code, name);
                    if (openDialog != dialog) return;
                    if (name != null) {
                        nameView.setText(name);
                    } else {
                        nameView.setText(R.string.no_name);
                        ownNameBox.setVisibility(View.VISIBLE);
                    }
                    showHints(content, code, info);
                    addon.onProductInfo(dialog, content, code, info);
                }
            });
        } else if (known != null) { // with a saved name alone nothing was looked up
            showHints(content, code, known);
            addon.onProductInfo(dialog, content, code, known);
        }
    }

    /** The name to show for an online answer (null: without one): the saved name of the user's own goes first. */
    String nameFor(String code, String answer) {
        return names.rememberAnswer(code, answer);
    }

    /** "Copy barcode" and "Open on Open Food Facts" in the unknown-barcode window (FEAT-004). */
    private void wireBarcodeLinks(View content, final String code) {
        content.findViewById(R.id.dlg_copy).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                copyBarcode(code);
            }
        });
        content.findViewById(R.id.dlg_off).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                openOnFoodFacts(code);
            }
        });
    }

    /**
     * The dairy jar or the maker hint, once product data are there. None for a barcode that no
     * database knows (name, categories and summary line all empty): nothing to read them from.
     */
    void showHints(View content, String code, ProductLookup.Info info) {
        if (info == null || noProductData(info)) return;
        if (info.isDepositJar()) showJar(content);
        else showMakerHint(content, rules.makerHint(code, info));
    }

    /** The databases answered, but none of them knows the barcode. */
    static boolean noProductData(ProductLookup.Info info) {
        return info != null && info.name == null
                && (info.categories == null || info.categories.isEmpty())
                && (info.summaryText == null || info.summaryText.trim().isEmpty());
    }

    /**
     * A yogurt or cream jar Open Food Facts marks as reusable glass (DairyJarCheck): 0.15 gets the
     * ring, the reason sits in the suggestion panel. Still one tap to count.
     */
    private void showJar(View content) {
        content.findViewById(R.id.dlg_help).setTag(DepositGuide.JAR);
        ((TextView) content.findViewById(R.id.dlg_hint_pick)).setText(R.string.jar_pick);
        TextView why = (TextView) content.findViewById(R.id.dlg_hint_trust);
        why.setText(R.string.jar_why);
        why.setTextColor(getColor(R.color.text_dim));
        content.findViewById(R.id.dlg_hint_meter).setVisibility(View.GONE);
        content.findViewById(R.id.dlg_hint).setVisibility(View.VISIBLE);
        ring((Button) content.findViewById(R.id.dlg_15));
        why.setPadding(0, why.getPaddingTop(), 0, why.getPaddingBottom());
        android.util.Log.i(Store.TAG, "reusable dairy jar: suggesting 0.15");
    }

    /**
     * Other barcodes of the same maker in the list all carry one deposit (MakerHint): that button
     * gets the ring, the reason sits in the suggestion panel. Only a hint — the user still taps.
     */
    private void showMakerHint(View content, int[] hint) {
        if (hint == null) return;
        int cents = hint[0];
        ((TextView) content.findViewById(R.id.dlg_hint_pick)).setText(getString(R.string.maker_pick, money(cents)));
        TextView why = (TextView) content.findViewById(R.id.dlg_hint_trust);
        why.setText(getString(R.string.maker_why, hint[1], money(cents)));
        why.setTextColor(getColor(R.color.text_dim));
        why.setPadding(0, why.getPaddingTop(), 0, why.getPaddingBottom());
        content.findViewById(R.id.dlg_hint_meter).setVisibility(View.GONE);
        content.findViewById(R.id.dlg_hint).setVisibility(View.VISIBLE);
        ring((Button) content.findViewById(CHOICE_IDS[choiceIndex(cents)]));
        android.util.Log.i(Store.TAG, "maker hint: " + cents + " cents from " + hint[1] + " siblings");
    }

    /** The suggestion ring, keeping the button's padding. */
    private void ring(Button b) {
        int left = b.getPaddingLeft(), top = b.getPaddingTop();
        int right = b.getPaddingRight(), bottom = b.getPaddingBottom();
        b.setBackground(tappable(bar(0, getColor(R.color.accent_dim), true)));
        b.setPadding(left, top, right, bottom);
        b.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
    }

    static final int[] CHOICE_IDS = {R.id.dlg_8, R.id.dlg_15, R.id.dlg_25, R.id.dlg_0};

    /** A rounded track filled from the start side to `share`; with a ring when `ring` is set. */
    android.graphics.drawable.Drawable bar(double share, int fillColor, boolean ring) {
        // As round as the rows (res/drawable/choice.xml); the thin meter comes out as a pill.
        float radius = 16 * getResources().getDisplayMetrics().density;
        android.graphics.drawable.GradientDrawable track = new android.graphics.drawable.GradientDrawable();
        track.setColor(getColor(R.color.surface_high));
        track.setCornerRadius(radius);
        android.graphics.drawable.GradientDrawable fill = new android.graphics.drawable.GradientDrawable();
        fill.setColor(fillColor);
        fill.setCornerRadius(radius);
        android.graphics.drawable.ClipDrawable clip = new android.graphics.drawable.ClipDrawable(
                fill, android.view.Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL);
        clip.setLevel((int) Math.round(Math.min(1, share) * 10000));
        android.graphics.drawable.GradientDrawable outline = new android.graphics.drawable.GradientDrawable();
        outline.setColor(android.graphics.Color.TRANSPARENT);
        outline.setCornerRadius(radius);
        if (ring) outline.setStroke((int) (3 * getResources().getDisplayMetrics().density), getColor(R.color.accent));
        return new android.graphics.drawable.LayerDrawable(
                new android.graphics.drawable.Drawable[]{track, clip, outline});
    }

    /** A row's background that ripples under the finger within its round corners. */
    android.graphics.drawable.Drawable tappable(android.graphics.drawable.Drawable content) {
        android.graphics.drawable.GradientDrawable mask = new android.graphics.drawable.GradientDrawable();
        mask.setColor(android.graphics.Color.WHITE);
        mask.setCornerRadius(16 * getResources().getDisplayMetrics().density);
        return new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(
                MaterialColors.getColor(this, android.R.attr.colorControlHighlight, 0)), content, mask);
    }

    static int choiceIndex(int cents) {
        return cents == DepositRules.REUSABLE_SMALL ? 0 : cents == DepositRules.REUSABLE ? 1
                : cents == DepositRules.SINGLE_USE ? 2 : 3;
    }

    /** The languages Settings offers, as language tags; the names stand in the strings lang_*. */
    private static final String[] LANGUAGES = {"de", "en", "tr", "ru", "ar", "pl", "uk", "fr", "es", "fa", "vi"};
    private static final int[] LANGUAGE_NAMES = {R.string.lang_de, R.string.lang_en, R.string.lang_tr,
            R.string.lang_ru, R.string.lang_ar, R.string.lang_pl, R.string.lang_uk,
            R.string.lang_fr, R.string.lang_es, R.string.lang_fa, R.string.lang_vi};
    private static final int[] THEME_MODES = {UiModeManager.MODE_NIGHT_AUTO, UiModeManager.MODE_NIGHT_NO,
            UiModeManager.MODE_NIGHT_YES, UiModeManager.MODE_NIGHT_YES};
    /** The index of "Black" in THEME_MODES: the dark design on pure black. */
    private static final int THEME_BLACK = 3;
    /** The design picked in Settings, as its index in THEME_MODES; missing means the system's. */
    private static final String THEME_FILE = "theme.txt";
    /** Whether the black design is picked; read before the screen is built. */
    private static boolean isNight(android.content.res.Configuration c) {
        return (c.uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }

    private static boolean isBlack(Context ctx) {
        return savedTheme(ctx) == THEME_BLACK;
    }

    /** The design picked in Settings (index in THEME_MODES); 0, the system's, while there is none. */
    private static int savedTheme(Context ctx) {
        try {
            int i = Integer.parseInt(String.valueOf(new Store(ctx).read(THEME_FILE)).trim());
            return i >= 0 && i < THEME_MODES.length ? i : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * From Android 12 on the system keeps the design, but a restored backup and an upgrade from an
     * older Android bring only theme.txt: when the screen shows the other design, the saved one is
     * handed to the system again, which then rebuilds the screen.
     */
    private void designBack() {
        if (android.os.Build.VERSION.SDK_INT < 31) return;
        int i = savedTheme(this);
        boolean dark = THEME_MODES[i] == UiModeManager.MODE_NIGHT_YES;
        if (i > 0 && dark != isNight(getResources().getConfiguration())) setNightMode(this, i);
    }

    /**
     * Hands design {@code i} (index in THEME_MODES) to the system. Android 12 and later keep a
     * per-app night mode themselves; below that AppCompat does it for the running app only, so
     * onCreate repeats it at every start (F-002, 19.11.2026).
     */
    private static void setNightMode(Context ctx, int i) {
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            ((UiModeManager) ctx.getSystemService(Context.UI_MODE_SERVICE)).setApplicationNightMode(THEME_MODES[i]);
        } else {
            AppCompatDelegate.setDefaultNightMode(THEME_MODES[i] == UiModeManager.MODE_NIGHT_YES
                    ? AppCompatDelegate.MODE_NIGHT_YES
                    : THEME_MODES[i] == UiModeManager.MODE_NIGHT_NO ? AppCompatDelegate.MODE_NIGHT_NO
                    : AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM);
        }
    }

    /** Below Android 12: the design saved in Settings, applied before the screen is built. */
    private static void applySavedNightMode(Context ctx) {
        if (android.os.Build.VERSION.SDK_INT >= 31) return;
        try {
            int i = Integer.parseInt(String.valueOf(new Store(ctx).read(THEME_FILE)).trim());
            if (i >= 0 && i < THEME_MODES.length) setNightMode(ctx, i);
        } catch (NumberFormatException ignored) {
            // no choice yet: the system's
        }
    }

    /** Set when a change in Settings rebuilds the screen, so Settings opens again right after. */
    private boolean reopenSettings;

    /**
     * Design and language. Both are handed to the system (per-app night mode, per-app language),
     * which keeps them across restarts and rebuilds the screen at once — nothing here waits for
     * a restart. The phone's own settings show the same language choice. Below Android 12
     * (design) and 13 (language) AppCompat keeps them instead (F-002, 19.11.2026).
     */
    private void showSettings() {
        if (openDialog != null && openDialog.isShowing()) return; // one window at a time (review 28.11.2026, F-003)
        scanner.setPaused(true);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);

        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(pad, pad / 2, pad, 0);

        Button howTo = sheetButton(R.drawable.ic_b_book, R.string.howto_open);
        Button pfand = sheetButton(R.drawable.ic_b_info, R.string.pfand_open);
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pp.topMargin = (int) (8 * getResources().getDisplayMetrics().density);
        Button statsButton = sheetButton(R.drawable.ic_b_stats, R.string.stats_open);
        Button learnedButton = sheetButton(R.drawable.ic_h_scan, R.string.learned_open);
        Button namesButton = sheetButton(R.drawable.ic_h_list, R.string.names_open);
        // Right under "Learned barcodes", where a user looks for them, and here rather than on that
        // page: on a new phone it is empty, and its buttons are taken (19.11.2026, G347).
        Button backupSaveButton = sheetButton(R.drawable.ic_b_save, R.string.backup_save);
        Button backupLoadButton = sheetButton(R.drawable.ic_b_load, R.string.backup_load);
        // About (and a local build's own settings) sit here, not under the page: three buttons down
        // there stacked up and had to be scrolled once the page grew. Two to a row, so the page fits
        // on one screen. What the app keeps (learned barcodes, saved names) shares a row (18.11.2026).
        Button addonButton = addon.settingsLabel() == 0 ? null
                : sheetButton(addon.settingsIcon(), addon.settingsLabel());
        Button aboutButton = sheetButton(R.drawable.ic_b_info, R.string.settings_about);
        Button mapButton = sheetButton(R.drawable.ic_h_shop, R.string.map_open);
        // FEAT-008: look a deposit up without counting; the banner on the main screen ends it.
        Button checkButton = sheetButton(R.drawable.ic_h_scan, R.string.check_open);
        LinearLayout.LayoutParams first = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        wrap.addView(pair(this, howTo, pfand), first);
        wrap.addView(pair(this, learnedButton, namesButton), pp);
        wrap.addView(backupSaveButton, pp);
        wrap.addView(backupLoadButton, pp);
        wrap.addView(pair(this, statsButton, aboutButton), pp);
        if (addonButton != null) wrap.addView(addonButton, pp);
        wrap.addView(checkButton, pp);
        wrap.addView(mapButton, pp);
        TextView mapNote = new TextView(this);
        mapNote.setText(R.string.map_note);
        mapNote.setTextColor(getColor(R.color.text_dim));
        mapNote.setTextSize(13);
        mapNote.setPadding(0, pad / 4, 0, 0);
        wrap.addView(mapNote);

        final MaterialSwitch soundSwitch = new MaterialSwitch(this);
        soundSwitch.setText(R.string.sound_switch);
        soundSwitch.setTextSize(16);
        soundSwitch.setChecked(sounds);
        soundSwitch.setPadding(0, pad / 2, 0, 0);
        wrap.addView(soundSwitch, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        soundSwitch.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                saveFailShown = false; // as the switches below (C-003)
                if (!store.write(SOUND_FILE, on ? "1" : "0")) {
                    b.setChecked(!on);
                    return;
                }
                sounds = on;
                if (on) tone();
            }
        });
        TextView soundNote = new TextView(this);
        soundNote.setText(R.string.sound_note);
        soundNote.setTextColor(getColor(R.color.text_dim));
        soundNote.setTextSize(13);
        wrap.addView(soundNote);

        // "Only on this phone" (18.11.2026): no product lookup leaves the app; ProductLookup holds the gate.
        final MaterialSwitch phoneOnly = new MaterialSwitch(this);
        phoneOnly.setText(R.string.phone_only_switch);
        phoneOnly.setTextSize(16);
        phoneOnly.setChecked(ProductLookup.phoneOnly());
        phoneOnly.setPadding(0, pad / 2, 0, 0);
        wrap.addView(phoneOnly, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        phoneOnly.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                // CompoundButton suppresses nested notifications during rollback (C-003).
                saveFailShown = false;
                if (!store.write(PHONE_ONLY_FILE, on ? "1" : "0")) {
                    b.setChecked(!on);
                    return;
                }
                ProductLookup.setPhoneOnly(on);
            }
        });
        TextView phoneOnlyNote = new TextView(this);
        phoneOnlyNote.setText(R.string.phone_only_note);
        phoneOnlyNote.setTextColor(getColor(R.color.text_dim));
        phoneOnlyNote.setTextSize(13);
        wrap.addView(phoneOnlyNote);

        // FEAT-006: off unless the user wants it, so a fresh install stores no list of returns.
        final MaterialSwitch keepHistory = new MaterialSwitch(this);
        keepHistory.setText(R.string.history_switch);
        keepHistory.setTextSize(16);
        keepHistory.setChecked(historyOn());
        keepHistory.setPadding(0, pad / 2, 0, 0);
        wrap.addView(keepHistory, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        keepHistory.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean on) {
                // CompoundButton suppresses nested notifications during rollback (C-003).
                saveFailShown = false;
                if (!store.write(HISTORY_FILE, on ? "1" : "0")) {
                    b.setChecked(!on);
                    return;
                }
            }
        });
        TextView historyNote = new TextView(this);
        // Keep the retention and device backup notice in sync with the history limit (C-033).
        historyNote.setText(getString(R.string.history_note, History.MAX));
        historyNote.setTextColor(getColor(R.color.text_dim));
        historyNote.setTextSize(13);
        wrap.addView(historyNote);

        wrap.addView(heading(R.string.settings_theme));
        final LinearLayout themes = themeRow(this, savedTheme(this), new ThemePicked() {
            @Override public boolean picked(int i) {
                boolean wasBlack = isBlack(MainActivity.this);
                saveFailShown = false;
                if (!store.write(THEME_FILE, String.valueOf(i))) return false;
                // Settings open again after a rebuild. Whether one comes cannot be told here (from
                // Android 12 on even Resources.getSystem() shows the app's design, not the phone's), so
                // the flag is always set; closing the window by hand clears it (F-029, W F-007).
                reopenSettings = true;
                boolean nightNow = isNight(getResources().getConfiguration());
                boolean nightThen = THEME_MODES[i] == UiModeManager.MODE_NIGHT_YES
                        || (THEME_MODES[i] == UiModeManager.MODE_NIGHT_AUTO
                            && isNight(android.content.res.Resources.getSystem().getConfiguration()))
                        || i == THEME_BLACK;
                setNightMode(MainActivity.this, i);
                // Dark and black are both night to the system, so it rebuilds nothing between them.
                // Where the night mode changes too, the system's own rebuild is merged with this one.
                // Below Android 12 AppCompat rebuilds for a night change itself; a second rebuild
                // there is left out (F-002, 19.11.2026).
                if (wasBlack != (i == THEME_BLACK)
                        && (android.os.Build.VERSION.SDK_INT >= 31 || nightNow == nightThen)) recreate();
                return true;
            }
        });
        wrap.addView(themes);

        TextView langHeading = heading(R.string.settings_language);
        langHeading.setText(languageHeading());
        wrap.addView(langHeading);
        // A drop-down, not a list of buttons: with eleven languages the list pushed everything below it off screen.
        List<String> langNames = new ArrayList<String>();
        langNames.add(getString(R.string.lang_system));
        for (int name : LANGUAGE_NAMES) langNames.add(getString(name));
        // A Material drop-down: an outlined field that opens the list of languages.
        com.google.android.material.textfield.TextInputLayout langBox = new com.google.android.material.textfield.TextInputLayout(
                this, null, com.google.android.material.R.attr.textInputOutlinedExposedDropdownMenuStyle);
        final com.google.android.material.textfield.MaterialAutoCompleteTextView langs =
                new com.google.android.material.textfield.MaterialAutoCompleteTextView(langBox.getContext());
        langs.setInputType(InputType.TYPE_NULL);
        langs.setSimpleItems(langNames.toArray(new String[0]));
        // AppCompat keeps the language on every Android version; from 13 on it is the system's own
        // per-app language, below it AppCompat stores it (F-002, 19.11.2026).
        LocaleListCompat chosen = AppCompatDelegate.getApplicationLocales();
        int langNow = 0;
        if (!chosen.isEmpty()) {
            String tag = chosen.get(0).getLanguage();
            for (int i = 0; i < LANGUAGES.length; i++) if (LANGUAGES[i].equals(tag)) langNow = i + 1;
        }
        langs.setText(langNames.get(langNow), false);
        langs.setContentDescription(getString(R.string.settings_language));
        langBox.addView(langs, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        wrap.addView(langBox);

        // Everything but English and German came from a machine translation.
        String shown = shownLanguage();
        if (!shown.startsWith("en") && !shown.startsWith("de")) {
            TextView note = new TextView(this);
            note.setText(R.string.machine_translated);
            note.setTextColor(getColor(R.color.text_dim));
            note.setPadding(0, pad / 2, 0, 0);
            wrap.addView(note);
        }

        final int langWas = langNow;
        langs.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> parent, View v, int pos, long id) {
                if (pos == langWas) return;
                reopenSettings = true;
                AppCompatDelegate.setApplicationLocales(pos == 0 ? LocaleListCompat.getEmptyLocaleList()
                        : LocaleListCompat.forLanguageTags(LANGUAGES[pos - 1]));
            }
        });

        ScrollView scroll = new ScrollView(this);
        scroll.addView(wrap);
        final AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.settings)
                .setView(scroll)
                .setPositiveButton(R.string.close, null)
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        if (openDialog == d) openDialog = null;
                        // Closed by hand, not by a rebuild: a choice that rebuilt nothing (the
                        // language already shown) must not open Settings at a later one (W F-007).
                        if (!isChangingConfigurations()) reopenSettings = false;
                        scanner.setPaused(false);
                    }
                })
                .create();
        howTo.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dialog.dismiss();
                openLater(new Runnable() {
                    @Override public void run() {
                        showHowTo();
                    }
                });
            }
        });
        pfand.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dialog.dismiss();
                openLater(new Runnable() {
                    @Override public void run() {
                        showPfand();
                    }
                });
            }
        });
        // Supermarket or beverage store, chosen in a small window of its own (FEAT-014, 25.11.2026).
        mapButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dialog.dismiss();
                openLater(new Runnable() {
                    @Override public void run() {
                        showMapChoice();
                    }
                });
            }
        });
        checkButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dialog.dismiss();
                setCheckOnly(true);
            }
        });
        if (addonButton != null) addonButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dialog.dismiss();
                openLater(new Runnable() {
                    @Override public void run() {
                        addon.showSettings();
                    }
                });
            }
        });
        aboutButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dialog.dismiss();
                openLater(new Runnable() {
                    @Override public void run() {
                        showAbout();
                    }
                });
            }
        });
        learnedButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dialog.dismiss();
                openLater(new Runnable() {
                    @Override public void run() {
                        showLearned();
                    }
                });
            }
        });
        namesButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dialog.dismiss();
                openLater(new Runnable() {
                    @Override public void run() {
                        showNames("");
                    }
                });
            }
        });
        backupSaveButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dialog.dismiss();
                saveLearned();
            }
        });
        backupLoadButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dialog.dismiss();
                loadLearned();
            }
        });
        statsButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dialog.dismiss();
                openLater(new Runnable() {
                    @Override public void run() {
                        showStats();
                    }
                });
            }
        });
        openDialog = dialog;
        dialog.show();
    }

    /** "1" while "Only on this phone" is on (Settings); missing means off, as before 18.11.2026. */
    private static final String PHONE_ONLY_FILE = "phone-only.txt";

    private boolean phoneOnly() {
        return store.switchOn(PHONE_ONLY_FILE, true);
    }

    /** Marks that the guide has been shown once; a new install shows it on its first start. */
    private static final String HOWTO_FILE = "howto.seen";
    private boolean howToPending;

    /**
     * The short guide: one card per thing the app does, each with its picture, then what goes to
     * Open Food Facts. A local build may add cards of its own before that one.
     */
    private void showHowTo() {
        store.write(HOWTO_FILE, "1");
        showCards(R.string.howto_title, join(new int[][]{
                {R.drawable.ic_h_scan, R.string.h_scan_t, R.string.h_scan},
                {R.drawable.ic_g_reuse, R.string.h_new_t, R.string.h_new},
                {R.drawable.ic_g_crate, R.string.h_hand_t, R.string.h_hand},
                {R.drawable.ic_h_list, R.string.h_list_t, R.string.h_list},
        }, addon.howToCards(), new int[][]{
                {R.drawable.ic_g_glass, R.string.h_names_t, R.string.h_names},
        }), R.string.h_rules);
    }

    /** The cards of several lists, one after the other. */
    private static int[][] join(int[][]... parts) {
        List<int[]> all = new ArrayList<int[]>();
        for (int[][] part : parts) all.addAll(java.util.Arrays.asList(part));
        return all.toArray(new int[0][]);
    }

    /** The German deposit system in one screen: what carries how much, what carries none, where it goes back. */
    private void showPfand() {
        showCards(R.string.pfand_title, new int[][]{
                {R.drawable.ic_g_logo, R.string.p_single_t, R.string.p_single},
                {R.drawable.ic_g_beer, R.string.p_beer_t, R.string.p_beer},
                {R.drawable.ic_g_reuse, R.string.p_reuse_t, R.string.p_reuse},
                {R.drawable.ic_g_crate, R.string.p_crate_t, R.string.p_crate},
                {R.drawable.ic_g_none, R.string.p_none_t, R.string.p_none},
                {R.drawable.ic_h_shop, R.string.p_return_t, R.string.p_return},
                {R.drawable.ic_h_receipt, R.string.p_receipt_t, R.string.p_receipt},
        }, R.string.p_source);
    }

    /** A window of cards, each a picture, a bold title and a line or two, with a note at the end. */
    private void showCards(int titleText, int[][] cards, int footer) {
        showCards(titleText, cards, footer, null);
    }

    /** As above; {@code back} (if any) opens once the cards are closed, e.g. About again. */
    private void showCards(int titleText, int[][] cards, int footer, final Runnable back) {
        scanner.setPaused(true);
        float density = getResources().getDisplayMetrics().density;
        int pad = (int) (20 * density);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(pad, pad / 2, pad, 0);
        for (int[] card : cards) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setBackgroundResource(R.drawable.choice);
            row.setPadding((int) (12 * density), (int) (10 * density), (int) (12 * density), (int) (10 * density));
            android.widget.ImageView icon = new android.widget.ImageView(this);
            icon.setImageResource(card[0]);
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams((int) (40 * density), (int) (40 * density));
            ip.setMarginEnd((int) (12 * density));
            row.addView(icon, ip);
            LinearLayout words = new LinearLayout(this);
            words.setOrientation(LinearLayout.VERTICAL);
            TextView title = new TextView(this);
            title.setText(card[1]);
            title.setTextColor(getColor(R.color.text));
            title.setTextSize(15);
            title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            words.addView(title);
            TextView body = new TextView(this);
            body.setText(card[2]);
            body.setTextColor(getColor(R.color.text_dim));
            body.setTextSize(13);
            addLinks(body);
            words.addView(body);
            row.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            rp.bottomMargin = (int) (8 * density);
            wrap.addView(row, rp);
        }
        TextView rules = new TextView(this);
        rules.setText(footer);
        rules.setTextColor(getColor(R.color.accent));
        rules.setTextSize(13);
        rules.setPadding(0, (int) (4 * density), 0, (int) (8 * density));
        addLinks(rules);
        wrap.addView(rules);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(wrap);
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(titleText)
                .setView(scroll)
                .setPositiveButton(R.string.ok, null)
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        if (openDialog == d) openDialog = null;
                        scanner.setPaused(false);
                        if (back != null) backTo(d, back);
                    }
                })
                .create();
        openDialog = dialog;
        dialog.show();
    }

    /**
     * Addresses in `text` become links. Linkify takes "PRIVACY.md" for one too (.md is Moldova) and
     * makes it http://PRIVACY.md; every address of the app's own is written with https://.
     */
    private static void addLinks(TextView text) {
        android.text.util.Linkify.addLinks(text,
                android.text.util.Linkify.WEB_URLS | android.text.util.Linkify.EMAIL_ADDRESSES);
        if (!(text.getText() instanceof android.text.Spannable)) return;
        android.text.Spannable linked = (android.text.Spannable) text.getText();
        for (android.text.style.URLSpan link
                : linked.getSpans(0, linked.length(), android.text.style.URLSpan.class)) {
            if (link.getURL().startsWith("http://")) linked.removeSpan(link);
        }
    }

    /**
     * What has been counted since this page came into the app (Stats): the sum, bottles scanned
     * and by hand, crates, each deposit amount, the months, learned barcodes (and whatever a local
     * build adds).
     * The bars are drawn by the app itself, no chart library.
     */
    private void showStats() {
        scanner.setPaused(true);
        float density = getResources().getDisplayMetrics().density;
        int pad = (int) (20 * density);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(pad, pad / 2, pad, 0);
        buildStats(this, wrap, stats, rules.learnedCount(), addon, false);
        Button historyButton = sheetButton(R.drawable.ic_h_list, R.string.history_open);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        hp.topMargin = (int) (8 * density);
        wrap.addView(historyButton, hp);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(wrap);
        final AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.stats_title)
                .setView(scroll)
                .setPositiveButton(R.string.close, null)
                .setNeutralButton(R.string.stats_reset, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        openLater(new Runnable() {
                            @Override public void run() {
                                confirmStatsReset();
                            }
                        });
                    }
                })
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        if (openDialog == d) openDialog = null;
                        scanner.setPaused(false);
                    }
                })
                .create();
        openDialog = dialog;
        historyButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dialog.dismiss();
                openLater(new Runnable() {
                    @Override public void run() {
                        showHistory(history);
                    }
                });
            }
        });
        dialog.show();
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL).setVisibility(stats.isEmpty() ? View.GONE : View.VISIBLE);
    }

    // --- return history (FEAT-006, 26.11.2026) --------------------------------

    private static final String HISTORY_FILE = "history-on.txt";

    private boolean historyOn() {
        return store.switchOn(HISTORY_FILE, false);
    }

    /**
     * The saved returns, newest first, with "Save as CSV" and "Save as PDF" and, while there are
     * any, "Delete history". `shown` is the real history, or a sample in memory for the page check.
     */
    private void showHistory(final History shown) {
        scanner.setPaused(true);
        float density = getResources().getDisplayMetrics().density;
        int pad = (int) (20 * density);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(pad, pad / 2, pad, 0);
        if (shown.isEmpty()) {
            wrap.addView(statsText(this, getString(historyOn() ? R.string.history_empty : R.string.history_off),
                    14, R.color.text));
        } else {
            wrap.addView(statsText(this, money(shown.totalCents()) + "  ·  "
                    + historyCounts(countItems(shown), countCrates(shown)), 16, R.color.text));
            Button csv = sheetButton(R.drawable.ic_b_save, R.string.history_csv);
            Button pdf = sheetButton(R.drawable.ic_b_save, R.string.history_pdf);
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            bp.topMargin = (int) (8 * density);
            wrap.addView(pair(this, csv, pdf), bp);
            csv.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { launchHistoryFile(historyCsv, ".csv"); }
            });
            pdf.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { launchHistoryFile(historyPdf, ".pdf"); }
            });
            java.time.format.DateTimeFormatter date = historyDateFormat();
            java.time.ZoneId zone = java.time.ZoneId.systemDefault();
            for (History.Entry e : shown.newestFirst()) {
                TextView row = statsText(this, date.format(e.date(zone)) + "  ·  " + money(e.cents)
                        + "\n" + historyCounts(e.items, e.crates), 14, R.color.text);
                row.setPadding(0, (int) (10 * density), 0, 0);
                wrap.addView(row);
            }
        }
        TextView note = statsText(this, getString(R.string.history_note, History.MAX), 12, R.color.text_dim);
        note.setPadding(0, (int) (12 * density), 0, (int) (8 * density));
        wrap.addView(note);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(wrap);
        AlertDialog.Builder b = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.history_title)
                .setView(scroll)
                .setPositiveButton(R.string.close, null)
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        if (openDialog == d) openDialog = null;
                        scanner.setPaused(false);
                    }
                });
        if (!shown.isEmpty()) {
            b.setNeutralButton(R.string.history_delete, new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    openLater(new Runnable() {
                        @Override public void run() {
                            confirmHistoryDelete();
                        }
                    });
                }
            });
        }
        AlertDialog dialog = b.create();
        openDialog = dialog;
        dialog.show();
    }

    // The page and PDF share a localized calendar date, independent of travel (C-026).
    private static java.time.format.DateTimeFormatter historyDateFormat() {
        return java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM)
                .withLocale(Locale.getDefault());
    }

    // Only the plural selector needs an int. Preserve the digits used by the supported
    // languages' rules and always format the actual long quantity (C-027).
    static int pluralCount(long n) {
        return n <= Integer.MAX_VALUE ? (int) n : (int) (1_000_000 + n % 1_000_000);
    }

    /** "3 items, 1 crate" with the language's plural forms (the history page). */
    private String historyCounts(long items, long crates) {
        return getString(R.string.history_counts,
                getResources().getQuantityString(R.plurals.items, pluralCount(items), items),
                getResources().getQuantityString(R.plurals.crates, pluralCount(crates), crates));
    }

    private static long countItems(History h) {
        long n = 0;
        for (History.Entry e : h.entries) n += e.items;
        return n;
    }

    private static long countCrates(History h) {
        long n = 0;
        for (History.Entry e : h.entries) n += e.crates;
        return n;
    }

    /** Deleting the history cannot be undone, so it asks first; list and statistics stay. */
    private void confirmHistoryDelete() {
        scanner.setPaused(true);
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.history_delete)
                .setMessage(R.string.history_delete_q)
                .setPositiveButton(R.string.history_delete_yes, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        saveFailShown = false;
                        History empty = new History();
                        if (!store.saveAllDeleted(History.FILE, () -> empty.save(store))) return;
                        history = empty;
                        Toast.makeText(MainActivity.this, R.string.history_deleted, Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        if (openDialog == d) openDialog = null;
                        scanner.setPaused(false);
                    }
                })
                .create();
        openDialog = dialog;
        dialog.show();
    }

    private void launchHistoryFile(ActivityResultLauncher<String> picker, String ending) {
        if (pageCheck != null || tappedAgain()) return;
        try {
            picker.launch("pfand-counter-returns-" + java.time.LocalDate.now() + ending);
        } catch (android.content.ActivityNotFoundException e) {
            Toast.makeText(this, R.string.history_save_failed, Toast.LENGTH_LONG).show();
        }
    }

    private void saveHistoryCsvTo(final android.net.Uri uri) {
        historyPending = true; // saved or not, the history page comes back, see onResume
        if (uri == null) return;
        final String csv = history.toCsv(java.time.ZoneId.systemDefault());
        writeHistoryFile(uri, new OutputOpen.Writer() {
            @Override public void write(java.io.OutputStream out) throws java.io.IOException {
                out.write(csv.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        });
    }

    private void saveHistoryPdfTo(final android.net.Uri uri) {
        historyPending = true; // saved or not, the history page comes back, see onResume
        if (uri == null || history.isEmpty()) return;
        // The texts are fetched here, on the screen's thread, in the language the user sees.
        // Dates as the history page shows them, in the user's language; the CSV keeps 2026-11-29.
        java.time.format.DateTimeFormatter date = historyDateFormat();
        java.time.ZoneId zone = java.time.ZoneId.systemDefault();
        java.time.LocalDate from = history.entries.get(0).date(zone), to = from;
        final List<String[]> rows = new ArrayList<String[]>();
        for (History.Entry e : history.entries) {
            java.time.LocalDate day = e.date(zone);
            if (day.isBefore(from)) from = day;
            if (day.isAfter(to)) to = day;
            rows.add(new String[]{date.format(day), money(e.cents), String.valueOf(e.items),
                    String.valueOf(e.crates)});
        }
        final String first = date.format(from), last = date.format(to);
        final String[] sum = {money(history.totalCents()),
                String.valueOf(countItems(history)), String.valueOf(countCrates(history))};
        final String title = getString(R.string.history_title), range = first + " - " + last,
                colDate = getString(R.string.history_col_date), colTotal = getString(R.string.history_col_total),
                colItems = getString(R.string.history_col_items), colCrates = getString(R.string.history_col_crates),
                sumLabel = getString(R.string.history_sum);
        writeHistoryFile(uri, new OutputOpen.Writer() {
            @Override public void write(java.io.OutputStream out) throws java.io.IOException {
                HistoryPdf.write(out, title, range, colDate, colTotal, colItems, colCrates, sumLabel, rows, sum);
            }
        });
    }

    /** Writes to the picked place off the main thread and tells the user how it went. */
    private void writeHistoryFile(final android.net.Uri uri, final OutputOpen.Writer what) {
        final android.content.ContentResolver resolver = getContentResolver();
        new Thread(new Runnable() {
            @Override public void run() {
                boolean ok = false;
                try {
                    OutputOpen.write(mode -> resolver.openOutputStream(uri, mode), what); // C-002
                    ok = true;
                } catch (Exception e) {
                    android.util.Log.w(Store.TAG, Store.failure("cannot save the history", e));
                }
                final boolean saved = ok;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        Toast.makeText(MainActivity.this, saved ? R.string.history_saved : R.string.history_save_failed,
                                Toast.LENGTH_LONG).show();
                    }
                });
            }
        }).start();
    }

    /** Three made-up returns for the page check: in memory only, never saved. */
    private static History historySample() {
        History h = new History();
        long now = System.currentTimeMillis();
        h.add(now - 2 * 86400000L, 1275, 49, 1);
        h.add(now - 86400000L, 380, 14, 0);
        h.add(now, 2350, 90, 2);
        return h;
    }

    /**
     * Everything the user taught, newest first: name, barcode, deposit. A tap renames or forgets
     * one entry; "Forget all" clears them after asking. The shipped list is not shown here.
     */
    private void showLearned() {
        scanner.setPaused(true);
        final List<String> codes = new ArrayList<String>();
        final List<DepositRules.Rule> learnedRules = new ArrayList<DepositRules.Rule>();
        for (Map.Entry<String, DepositRules.Rule> e : rules.learnedList().entrySet()) {
            codes.add(e.getKey());
            learnedRules.add(e.getValue());
        }
        Collections.reverse(codes);
        Collections.reverse(learnedRules);
        String[] rows = new String[codes.size()];
        // Read aloud without the 13 digits, which stay on screen: name, amount and, as in the saved
        // names, whether the user typed the name (F-030, 19.11.2026).
        final String[] said = new String[codes.size()];
        for (int i = 0; i < rows.length; i++) {
            DepositRules.Rule r = learnedRules.get(i);
            String name = hasName(r.name) ? r.name : standIn(r.crate);
            String value = r.cents == DepositRules.NONE ? getString(R.string.no_deposit_title)
                    : money(r.cents) + (r.crate ? " " + getString(R.string.crate_tag) : "");
            rows[i] = name + "\n" + codes.get(i) + "  ·  " + value;
            SavedNames.Entry saved = names.get(codes.get(i));
            boolean typed = saved != null && saved.typed && saved.name.equals(r.name);
            said[i] = name + ", " + value + (typed ? ", " + getString(R.string.names_typed) : "");
        }
        AlertDialog.Builder b = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.learned_open)
                .setPositiveButton(R.string.close, null)
                .setNegativeButton(R.string.contribute_open, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        openLater(new Runnable() {
                            @Override public void run() {
                                showContribute(rules.learnedList());
                            }
                        });
                    }
                })
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        if (openDialog == d) openDialog = null;
                        scanner.setPaused(false);
                    }
                });
        if (rows.length == 0) {
            b.setMessage(R.string.learned_empty);
        } else {
            b.setItems(rows, new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    final String code = codes.get(which);
                    final DepositRules.Rule r = learnedRules.get(which);
                    openLater(new Runnable() {
                        @Override public void run() {
                            learnedEntry(code, r);
                        }
                    });
                }
            });
            b.setNeutralButton(R.string.forget_all, new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    openLater(new Runnable() {
                        @Override public void run() {
                            confirmForgetAll();
                        }
                    });
                }
            });
        }
        final AlertDialog dialog = b.create();
        openDialog = dialog;
        dialog.show();
        if (rows.length > 0) tweakItems(dialog, null, said);
        // Holding an entry opens the same menu as a tap: rename, deposit, forget.
        if (dialog.getListView() != null) {
            dialog.getListView().setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
                @Override public boolean onItemLongClick(AdapterView<?> parent, View v, int position, long id) {
                    final String code = codes.get(position);
                    final DepositRules.Rule r = learnedRules.get(position);
                    dialog.dismiss();
                    openLater(new Runnable() {
                        @Override public void run() {
                            learnedEntry(code, r);
                        }
                    });
                    return true;
                }
            });
        }
    }

    /** A new deposit for a taught barcode; list lines of it follow, the statistics too. */
    private void learnedDeposit(final String code, final DepositRules.Rule r, final Runnable after) {
        scanner.setPaused(true);
        final int crateCents = CrateSheet.crateValue(store);
        final int[] values = {DepositRules.REUSABLE_SMALL, DepositRules.REUSABLE,
                DepositRules.SINGLE_USE, crateCents, DepositRules.NONE};
        String[] labels = {getString(R.string.d8), getString(R.string.d15), getString(R.string.d25),
                getString(R.string.d_crate_fmt, money(crateCents)), getString(R.string.no_deposit_title)};
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.change_deposit)
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        int cents = values[which];
                        boolean crate = which == 3;
                        // The name as it is now: it may have arrived while these windows were open.
                        DepositRules.Rule now = rules.isLearned(code) ? rules.lookup(code) : r;
                        rules.learn(code, cents, nameToLearn(now.name), crate, DepositRules.ORIGIN_TAPPED);
                        lastCount.forget(); // the list changed: "Undo last" must not reach past it
                        linesFollow(code, cents, crate, false);
                        saveCount();
                        refresh();
                        openLater(after);
                    }
                })
                .setNegativeButton(R.string.cancel, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        openLater(after);
                    }
                })
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        if (openDialog == d) openDialog = null;
                        scanner.setPaused(false);
                    }
                })
                .create();
        openDialog = dialog;
        dialog.show();
        crateChoiceOff(dialog, 3, crateCents);
    }

    /**
     * The lines of `code` on the list take its new learned amount, the statistics follow; with
     * NONE they go. `onlyChanged` skips lines already at that amount (a backup file). True when
     * a line changed. The caller saves the list.
     */
    private boolean linesFollow(String code, int cents, boolean crate, boolean onlyChanged) {
        boolean changed = false;
        for (CountSession.Line l : new ArrayList<CountSession.Line>(session.lines())) {
            if (!CountSession.sameCode(l.code, code)) continue;
            boolean same = cents != DepositRules.NONE && l.cents == cents && l.crate == crate;
            if (onlyChanged && same) continue;
            changed = true;
            // The same again books nothing: pieces without a month would move to another one.
            if (!same) countStats(l.bookings(), l.crate, l.cents, -1);
            if (cents == DepositRules.NONE) {
                session.remove(l);
            } else {
                if (!same) countStats(l.bookings(), crate, cents, 1);
                if (!hasName(l.name)) l.name = standIn(crate);
                if (!session.setDeposit(l, cents, crate, MainActivity.this::hasName,
                        CountSession.LEARNED)) quantityLimit();
            }
        }
        return changed;
    }

    /**
     * With the crate deposit at 0 the crate entry of a deposit list is shown but greyed out and
     * cannot be picked, as in the new-barcode window (F-020, decided 19.11.2026).
     */
    private void crateChoiceOff(AlertDialog dialog, int at, int crateCents) {
        if (crateCents > 0) return;
        ListView list = dialog.getListView();
        int count = list == null ? 0 : list.getCount();
        if (at < 0 || at >= count) return;   // no such entry: nothing to grey out
        boolean[] on = new boolean[count];
        java.util.Arrays.fill(on, true);
        on[at] = false;
        tweakItems(dialog, on, null);
    }

    /**
     * Changes a list a window got from setItems(), once it shows: entries that cannot be picked
     * (`on` false: greyed out, TalkBack says so) and what TalkBack reads for each (`said`, null to
     * keep the text). 19.11.2026, F-020 and F-030.
     */
    static void tweakItems(AlertDialog dialog, final boolean[] on, final String[] said) {
        final ListView list = dialog.getListView();
        if (list == null || list.getAdapter() == null) return;
        final android.widget.ListAdapter inner = list.getAdapter();
        list.setAdapter(new android.widget.BaseAdapter() {
            @Override public int getCount() { return inner.getCount(); }
            @Override public Object getItem(int i) { return inner.getItem(i); }
            @Override public long getItemId(int i) { return inner.getItemId(i); }
            @Override public boolean hasStableIds() { return inner.hasStableIds(); }
            @Override public int getViewTypeCount() { return inner.getViewTypeCount(); }
            @Override public int getItemViewType(int i) { return inner.getItemViewType(i); }
            @Override public boolean areAllItemsEnabled() {
                if (on != null) for (boolean b : on) if (!b) return false;
                return true;
            }
            @Override public boolean isEnabled(int i) {
                return (on == null || i >= on.length || on[i]) && inner.isEnabled(i);
            }
            @Override public View getView(int i, View convertView, ViewGroup parent) {
                View v = inner.getView(i, convertView, parent);
                boolean enabled = isEnabled(i);
                v.setEnabled(enabled);
                v.setAlpha(enabled ? 1f : 0.38f);   // Material's disabled text
                if (said != null && i < said.length) v.setContentDescription(said[i]);
                return v;
            }
        });
    }

    private void learnedEntry(final String code, final DepositRules.Rule r) {
        scanner.setPaused(true);
        final Runnable backToList = new Runnable() {
            @Override public void run() {
                showLearned();
            }
        };
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(hasName(r.name) ? r.name : standIn(r.crate))
                .setItems(new String[]{getString(R.string.rename_line), getString(R.string.change_deposit),
                                getString(R.string.forget_code)},
                        new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int which) {
                                if (which == 0) {
                                    openLater(new Runnable() {
                                        @Override public void run() {
                                            // The name as it is now: it may have arrived meanwhile.
                                            DepositRules.Rule now = rules.isLearned(code) ? rules.lookup(code) : r;
                                            renameCode(code, now.name, backToList);
                                        }
                                    });
                                } else if (which == 1) {
                                    openLater(new Runnable() {
                                        @Override public void run() {
                                            learnedDeposit(code, r, backToList);
                                        }
                                    });
                                } else {
                                    lastCount.rulesChanged(); // "Undo last" leaves what was forgotten here alone
                                    saveFailShown = false;
                                    if (rules.forget(code)) {
                                        Toast.makeText(MainActivity.this, forgottenText(code, R.string.forgotten),
                                                Toast.LENGTH_SHORT).show();
                                    }
                                    openLater(backToList);
                                }
                            }
                        })
                .setNegativeButton(R.string.cancel, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        openLater(backToList);
                    }
                })
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        if (openDialog == d) openDialog = null;
                        scanner.setPaused(false);
                    }
                })
                .create();
        openDialog = dialog;
        dialog.show();
    }

    // A deleted override may expose the shipped amount again (C-032).
    private String forgottenText(String code, int askAgain) {
        DepositRules.Rule fallback = rules.lookup(code);
        return fallback == null ? getString(askAgain) : getString(R.string.forgotten_list, amountText(fallback));
    }

    /** Forgetting everything taught cannot be undone, so it asks first; the count stays. */
    private void confirmForgetAll() {
        scanner.setPaused(true);
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.forget_all)
                .setMessage(getString(R.string.forget_all_q, rules.learnedCount()))
                .setPositiveButton(R.string.forget_all_yes, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        saveFailShown = false;
                        if (!rules.forgetAll()) return;
                        lastCount.rulesChanged();
                        Toast.makeText(MainActivity.this, R.string.forget_all_done, Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        if (openDialog == d) openDialog = null;
                        scanner.setPaused(false);
                    }
                })
                .create();
        openDialog = dialog;
        dialog.show();
    }

    // --- contribute learned barcodes to the shipped list -----------------------

    private Contribution.Text contribution(Map<String, DepositRules.Rule> learned, boolean ownNames) {
        return Contribution.build(learned, rules::shipped, names::get, extra != null || addon != Addon.NONE,
                ownNames);
    }

    /**
     * Says what would go to the project, shows it, and hands it to the mail app on the user's tap.
     * The app sends nothing itself.
     */
    private void showContribute(final Map<String, DepositRules.Rule> learned) {
        scanner.setPaused(true);
        float density = getResources().getDisplayMetrics().density;
        int pad = (int) (20 * density);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(pad, 0, pad, 0);
        final Contribution.Text[] text = {contribution(learned, false)};
        final boolean any = text[0].total > 0;
        wrap.addView(dialogText(getString(any ? R.string.contribute_body : R.string.contribute_empty)));
        if (text[0].unconfirmed > 0) {
            wrap.addView(dialogText(getResources().getQuantityString(R.plurals.contribute_unconfirmed,
                    text[0].unconfirmed, text[0].unconfirmed)));
        }
        final TextView count = dialogText("");
        final TextView preview = dialogText("");
        final android.widget.CheckBox own = new android.widget.CheckBox(this);
        if (any) {
            own.setText(R.string.contribute_names);
            own.setTextColor(getColor(R.color.text));
            wrap.addView(own);
            wrap.addView(count);
            Button show = dialogButton(this, false);
            show.setText(R.string.contribute_show);
            show.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    v.setVisibility(View.GONE);
                    preview.setVisibility(View.VISIBLE);
                }
            });
            wrap.addView(show);
            preview.setTypeface(android.graphics.Typeface.MONOSPACE);
            preview.setTextSize(12);
            preview.setTextDirection(View.TEXT_DIRECTION_LTR);
            preview.setTextIsSelectable(true);
            preview.setVisibility(View.GONE);
            wrap.addView(preview);
        }
        final Runnable update = new Runnable() {
            @Override public void run() {
                Contribution.Text t = text[0];
                count.setText(t.included < t.total
                        ? getString(R.string.contribute_cut, t.included, t.total)
                        : getResources().getQuantityString(R.plurals.contribute_count, t.included, t.included));
                preview.setText(t.body);
            }
        };
        if (any) update.run();
        own.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean checked) {
                text[0] = contribution(learned, checked);
                update.run();
            }
        });
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.contribute_open)
                .setView(scrolling(wrap))
                .setNegativeButton(any ? R.string.cancel : R.string.close, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        openLater(new Runnable() {
                            @Override public void run() {
                                showLearned();
                            }
                        });
                    }
                })
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        if (openDialog == d) openDialog = null;
                        scanner.setPaused(false);
                    }
                });
        if (any) {
            builder.setPositiveButton(R.string.contribute_send, new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    sendContribution(text[0]);
                }
            });
        }
        AlertDialog dialog = builder.create();
        openDialog = dialog;
        dialog.show();
    }

    /** To the mail app; without one the share sheet, and if even that fails the clipboard. */
    private void sendContribution(Contribution.Text text) {
        String subject = Contribution.subject(text.included);
        Intent mail = new Intent(Intent.ACTION_SENDTO, android.net.Uri.parse("mailto:" + Contribution.ADDRESS))
                .putExtra(Intent.EXTRA_EMAIL, new String[]{Contribution.ADDRESS})
                .putExtra(Intent.EXTRA_SUBJECT, subject)
                .putExtra(Intent.EXTRA_TEXT, text.body);
        try {
            startActivity(mail);
            return;
        } catch (android.content.ActivityNotFoundException e) {
            Toast.makeText(this, getString(R.string.contribute_no_mail, Contribution.ADDRESS),
                    Toast.LENGTH_LONG).show();
        }
        Intent send = new Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_EMAIL, new String[]{Contribution.ADDRESS})
                .putExtra(Intent.EXTRA_SUBJECT, subject)
                .putExtra(Intent.EXTRA_TEXT, text.body);
        try {
            startActivity(Intent.createChooser(send, getString(R.string.contribute_open)));
        } catch (android.content.ActivityNotFoundException e) {
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm == null) return;
            cm.setPrimaryClip(android.content.ClipData.newPlainText("contribution", text.body));
            Toast.makeText(this, getString(R.string.contribute_copied, Contribution.ADDRESS), Toast.LENGTH_LONG).show();
        }
    }

    /** The page check's sample: in memory only. */
    private Map<String, DepositRules.Rule> contributeSample() {
        Map<String, DepositRules.Rule> sample = new java.util.LinkedHashMap<String, DepositRules.Rule>();
        sample.put("4000000000006", new DepositRules.Rule(DepositRules.REUSABLE, getString(R.string.name_field),
                true, false, DepositRules.ORIGIN_TAPPED));
        return sample;
    }

    // --- learned barcodes to a file and back (19.11.2026, G347) ---------------

    /** Asks the system where the file goes; saveLearnedTo writes it there. */
    private void saveLearned() {
        if (pageCheck != null) return;
        if (rules.learnedCount() == 0) {
            Toast.makeText(this, R.string.backup_empty, Toast.LENGTH_LONG).show();
            return;
        }
        try {
            backupSave.launch(LearnedBackup.fileName(java.time.LocalDate.now().toString()));
        } catch (android.content.ActivityNotFoundException e) {
            Toast.makeText(this, R.string.backup_save_failed, Toast.LENGTH_LONG).show();
        }
    }

    /** The picked place (null: the user went back). Written off the main thread. */
    private void saveLearnedTo(final android.net.Uri uri) {
        if (uri == null) return;
        // What the file will hold, so the toast counts what really went in (LearnedBackup.exportable).
        final java.util.Map<String, DepositRules.Rule> learned = LearnedBackup.exportable(rules.learnedList());
        final android.content.ContentResolver resolver = getContentResolver();
        new Thread(new Runnable() {
            @Override public void run() {
                boolean ok = false;
                try {
                    OutputOpen.write(mode -> resolver.openOutputStream(uri, mode), out -> // C-002
                            out.write(LearnedBackup.export(learned, java.time.LocalDate.now().toString())
                                    .getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                    ok = true;
                } catch (Exception e) {
                    android.util.Log.w(Store.TAG, Store.failure("cannot save the learned barcodes", e));
                }
                final boolean saved = ok;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        Toast.makeText(MainActivity.this, saved
                                ? getString(R.string.backup_saved, learned.size())
                                : getString(R.string.backup_save_failed), Toast.LENGTH_LONG).show();
                    }
                });
            }
        }, "backup-save").start();
    }

    /** Asks the system for the file; loadLearnedFrom reads it. */
    private void loadLearned() {
        if (pageCheck != null) return;
        try {
            // Not only JSON: some file managers call a .json file plain text or just bytes.
            backupLoad.launch(new String[]{LearnedBackup.MIME, "text/*", "application/octet-stream"});
        } catch (android.content.ActivityNotFoundException e) {
            Toast.makeText(this, R.string.backup_read_failed, Toast.LENGTH_LONG).show();
        }
    }

    /**
     * The picked file (null: the user went back), read and checked off the main thread
     * (LearnedBackup.read, parse); nothing changes before the user chose in the preview.
     */
    private void loadLearnedFrom(final android.net.Uri uri) {
        if (uri == null) return;
        final android.content.ContentResolver resolver = getContentResolver();
        new Thread(new Runnable() {
            @Override public void run() {
                java.util.Map<String, DepositRules.Rule> file = null;
                int why = 0;
                try (java.io.InputStream in = resolver.openInputStream(uri)) {
                    if (in == null) throw new java.io.IOException("no stream");
                    file = LearnedBackup.parse(LearnedBackup.read(in));
                } catch (LearnedBackup.BadFile e) {
                    android.util.Log.w(Store.TAG, "backup file refused: reason " + e.why); // C-017
                    why = e.why;
                } catch (Exception e) {
                    android.util.Log.w(Store.TAG, Store.failure("cannot read the backup file", e));
                    why = -1;
                } catch (OutOfMemoryError e) { // another app's file of many small parts; its tree is gone again
                    why = LearnedBackup.TOO_BIG;
                }
                final java.util.Map<String, DepositRules.Rule> got = file;
                final int problem = why;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (got == null) {
                            if (mayShow()) showWhenFree(() -> showBackupError(problem));
                            else Toast.makeText(MainActivity.this, backupErrorText(problem), Toast.LENGTH_LONG).show();
                            return;
                        }
                        // Stand-ins ("Unknown product") are not names, as when the app learns one.
                        java.util.Map<String, DepositRules.Rule> clean =
                                LearnedBackup.renamed(got, MainActivity.this::nameToLearn);
                        MainActivity screen = isDestroyed() ? front.get() : MainActivity.this;
                        if (screen != null && screen.mayShow()) screen.previewWhenFree(clean);
                        else backupPending = clean;
                    }
                });
            }
        }, "backup-load").start();
    }

    /** Compared only as the window opens: a barcode learned while it waited is no longer new. */
    private void previewWhenFree(java.util.Map<String, DepositRules.Rule> file) {
        showWhenFree(() -> showBackupPreview(LearnedBackup.compare(rules.learnedList(), file)));
    }

    private int backupErrorText(int why) {
        switch (why) {
            case LearnedBackup.NOT_OURS: return R.string.backup_not_ours;
            case LearnedBackup.NEWER: return R.string.backup_newer;
            case LearnedBackup.DAMAGED: return R.string.backup_damaged;
            case LearnedBackup.TOO_BIG: return R.string.backup_too_big;
            default: return R.string.backup_read_failed;
        }
    }

    /** Why a file was not loaded; nothing changed. */
    private void showBackupError(int why) {
        scanner.setPaused(true);
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.backup_load)
                .setMessage(backupErrorText(why))
                .setPositiveButton(R.string.ok, null)
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        if (openDialog == d) openDialog = null;
                        scanner.setPaused(false);
                    }
                })
                .create();
        openDialog = dialog;
        dialog.show();
    }

    /** A rule's amount as the learned page shows it: "0,25 €", "1,50 € crate" or "No deposit". */
    private String amountText(DepositRules.Rule r) {
        return r.cents == DepositRules.NONE ? getString(R.string.no_deposit_title)
                : money(r.cents) + (r.crate ? " " + getString(R.string.crate_tag) : "");
    }

    /**
     * What the file would change: counts and up to five different amounts, then the user's choice.
     * Nothing is overwritten unasked: "Add new only" leaves every learned amount as it is, only the
     * second button takes the file's amounts. Same entries are never touched.
     */
    private void showBackupPreview(final LearnedBackup.Preview p) {
        scanner.setPaused(true);
        int inFile = p.fresh.size() + p.same.size() + p.differ.size();
        StringBuilder text = new StringBuilder(getString(R.string.backup_counts, inFile, p.fresh.size(),
                p.same.size(), p.differ.size()));
        int shown = 0;
        boolean reader = screenReaderOn();
        // What each button would do to the current list; the button's name says which (C-004).
        if (!p.differ.isEmpty()) {
            LearnedBackup.Impact all = LearnedBackup.impact(LearnedBackup.toApply(p, true), rules.learnedList(),
                    session, rules::lookup);
            text.append("\n\n").append(getString(R.string.backup_add_all)).append(":\n")
                    .append(getString(R.string.backup_impact, all.overrides.size(), all.changed, all.removed));
        }
        if (!p.fresh.isEmpty()) {
            LearnedBackup.Impact impact = LearnedBackup.impact(p.fresh, rules.learnedList(), session, rules::lookup);
            text.append("\n\n");
            if (!p.differ.isEmpty()) text.append(getString(R.string.backup_add_new)).append(":\n");
            text.append(getString(R.string.backup_impact, impact.overrides.size(), impact.changed, impact.removed));
            int examples = 0;
            for (Map.Entry<String, DepositRules.Rule> entry : impact.overrides.entrySet()) {
                if (examples++ == 3) break;
                DepositRules.Rule old = entry.getValue(), next = p.fresh.get(entry.getKey());
                String label = hasName(old.name) ? old.name : hasName(next.name) ? next.name
                        : reader ? standIn(next.crate) : entry.getKey();
                text.append("\n").append(getString(R.string.backup_override, label, amountText(old), amountText(next)));
            }
        }
        for (java.util.Map.Entry<String, DepositRules.Rule> e : p.differ.entrySet()) {
            if (shown++ == 5) {
                text.append("\n…");
                break;
            }
            DepositRules.Rule mine = p.mine.get(e.getKey());
            // The name where there is one; the digits only without TalkBack, as in the other windows.
            String which = mine != null && hasName(mine.name) ? mine.name
                    : hasName(e.getValue().name) ? e.getValue().name
                    : reader ? standIn(e.getValue().crate) : e.getKey();
            text.append(shown == 1 ? "\n\n" : "\n").append(getString(R.string.backup_example, which,
                    mine == null ? "" : amountText(mine), amountText(e.getValue())));
        }
        boolean anything = !p.fresh.isEmpty() || !p.differ.isEmpty();
        if (!anything) text.append("\n\n").append(getString(R.string.backup_nothing_new));
        TextView message = new TextView(this);
        message.setText(text);
        message.setTextSize(16);
        message.setTextColor(getColor(R.color.text));
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        message.setPadding(pad, pad / 2, pad, 0);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.addView(message);
        // The two choices as full-width buttons: the second label is long in every language and
        // a dialog's button bar would cut or stack it out of order.
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(pad, pad / 2, pad, 0);
        Button addNew = null, addAll = null;
        if (!p.fresh.isEmpty()) {
            addNew = dialogButton(this, p.differ.isEmpty());
            addNew.setText(R.string.backup_add_new);
            wrap.addView(addNew, lp);
        }
        if (!p.differ.isEmpty()) {
            addAll = dialogButton(this, p.fresh.isEmpty());
            addAll.setText(R.string.backup_add_all);
            wrap.addView(addAll, lp);
        }
        final AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.backup_load)
                .setView(scrolling(wrap))
                .setNegativeButton(anything ? R.string.cancel : R.string.close, null)
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        if (openDialog == d) openDialog = null;
                        scanner.setPaused(false);
                    }
                })
                .create();
        if (addNew != null) addNew.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dialog.dismiss();
                applyBackup(p, false);
            }
        });
        if (addAll != null) addAll.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dialog.dismiss();
                applyBackup(p, true);
            }
        });
        openDialog = dialog;
        dialog.show();
    }

    /**
     * The user's choice: in one write (DepositRules.putAll), lines of a changed barcode on the
     * list follow as after a new deposit on the learned page, a toast says how many.
     */
    private void applyBackup(LearnedBackup.Preview p, boolean useFileAmounts) {
        if (pageCheck != null) return;
        java.util.Map<String, DepositRules.Rule> apply = LearnedBackup.toApply(p, useFileAmounts);
        saveFailShown = false;
        int before = rules.learnedCount();
        Map<String, DepositRules.Rule> accepted = rules.putAll(apply);
        if (accepted == null) return;
        int added = rules.learnedCount() - before;
        lastCount.rulesChanged(); // "Undo last" leaves the loaded barcodes as they are now
        boolean saved = LearnedBackup.updateList(accepted,
                (key, rule) -> linesFollow(key, rule.cents, rule.crate, true), () -> {
                    lastCount.forget();
                    return saveCount();
                });
        refresh();
        if (!saved) return;
        int changed = accepted.size() - added;
        Toast.makeText(this, getString(R.string.backup_done, added, changed), Toast.LENGTH_LONG).show();
    }

    // --- saved names (18.11.2026) -------------------------------------------

    /**
     * The product names kept on the phone (SavedNames), last used first, with a search field. A tap
     * renames or deletes one; "Delete all" clears them after asking. A page of its own next to
     * "Learned barcodes", not merged into it: that page holds deposit decisions, this one only
     * labels (also of barcodes from the shipped list), and one "delete all" for both would be
     * easy to mix up. `query` is what the search field held, kept across a rename.
     */
    private void showNames(String query) {
        scanner.setPaused(true);
        float density = getResources().getDisplayMetrics().density;
        int pad = (int) (20 * density);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(pad, pad / 2, pad, 0);
        final EditText search = new com.google.android.material.textfield.TextInputEditText(this);
        search.setSingleLine(true);
        search.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_FILTER);
        search.setText(query);
        final TextView empty = new TextView(this);
        empty.setTextColor(getColor(R.color.text_dim));
        empty.setPadding(0, pad / 2, 0, pad / 2);
        final ListView list = new ListView(this);
        list.setDivider(null);
        final List<SavedNames.Entry> shown = new ArrayList<SavedNames.Entry>();
        final java.text.DateFormat days = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM);
        final BaseAdapter rows = new BaseAdapter() {
            @Override public int getCount() {
                return shown.size();
            }

            @Override public Object getItem(int position) {
                return shown.get(position);
            }

            @Override public long getItemId(int position) {
                return position;
            }

            @Override public View getView(int position, View convertView, ViewGroup parent) {
                return nameRow(convertView, shown.get(position), days);
            }
        };
        list.setAdapter(rows);
        final Runnable filter = new Runnable() {
            @Override public void run() {
                shown.clear();
                shown.addAll(names.newestFirst(search.getText().toString()));
                rows.notifyDataSetChanged();
                empty.setText(names.size() == 0 ? R.string.names_empty : R.string.names_none_found);
                empty.setVisibility(shown.isEmpty() ? View.VISIBLE : View.GONE);
                list.setVisibility(shown.isEmpty() ? View.GONE : View.VISIBLE);
            }
        };
        filter.run();
        search.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence t, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence t, int start, int before, int count) { }
            @Override public void afterTextChanged(android.text.Editable t) {
                filter.run();
            }
        });
        if (names.size() > 0) wrap.addView(boxed(this, search, R.string.names_search));
        wrap.addView(empty);
        wrap.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        AlertDialog.Builder b = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.names_open)
                .setView(wrap)
                .setPositiveButton(R.string.close, null)
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        if (openDialog == d) openDialog = null;
                        scanner.setPaused(false);
                    }
                });
        if (names.size() > 0) {
            b.setNeutralButton(R.string.names_delete_all, new DialogInterface.OnClickListener() {
                @Override public void onClick(DialogInterface d, int which) {
                    openLater(new Runnable() {
                        @Override public void run() {
                            confirmNamesClear();
                        }
                    });
                }
            });
        }
        final AlertDialog dialog = b.create();
        AdapterView.OnItemClickListener open = new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> parent, View v, int position, long id) {
                final SavedNames.Entry e = shown.get(position);
                final String q = search.getText().toString();
                dialog.dismiss();
                openLater(new Runnable() {
                    @Override public void run() {
                        nameEntry(e, q);
                    }
                });
            }
        };
        list.setOnItemClickListener(open);
        // Holding an entry opens the same menu as a tap, as on "Learned barcodes".
        list.setOnItemLongClickListener(new AdapterView.OnItemLongClickListener() {
            @Override public boolean onItemLongClick(AdapterView<?> parent, View v, int position, long id) {
                open.onItemClick(parent, v, position, id);
                return true;
            }
        });
        openDialog = dialog;
        dialog.show();
    }

    /** One saved name: the name, then barcode, day of last use, and "named by you" if typed. */
    private View nameRow(View convertView, SavedNames.Entry e, java.text.DateFormat days) {
        LinearLayout row = convertView instanceof LinearLayout ? (LinearLayout) convertView : null;
        float density = getResources().getDisplayMetrics().density;
        if (row == null) {
            row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setMinimumHeight((int) (48 * density));
            row.setPadding(0, (int) (8 * density), 0, (int) (8 * density));
            TextView name = new TextView(this);
            name.setId(R.id.row_name);     // LayoutCheck lets a long product name end in "…"
            name.setTextColor(getColor(R.color.text));
            name.setTextSize(15);
            name.setMaxLines(2);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            TextView sub = new TextView(this);
            sub.setId(R.id.row_sub);
            sub.setTextColor(getColor(R.color.text_dim));
            sub.setTextSize(12);
            sub.setMaxLines(1);
            sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.addView(name);
            row.addView(sub);
        }
        String day = days.format(new java.util.Date(e.used));
        String sub = e.code + " · " + day + (e.typed ? " · " + getString(R.string.names_typed) : "");
        ((TextView) row.findViewById(R.id.row_name)).setText(e.name);
        ((TextView) row.findViewById(R.id.row_sub)).setText(sub);
        // Read aloud without the digits, as in the dialogs: name, day, and who named it.
        row.setContentDescription(e.name + ", " + day + (e.typed ? ", " + getString(R.string.names_typed) : ""));
        return row;
    }

    /** Rename (list lines and a learned entry follow, see renameCode) or delete one saved name. */
    private void nameEntry(final SavedNames.Entry e, final String query) {
        scanner.setPaused(true);
        final Runnable backToList = new Runnable() {
            @Override public void run() {
                showNames(query);
            }
        };
        // Cancel or a tap outside goes back to the list, as renameCode does (18.11.2026).
        final boolean[] chose = {false};
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(e.name)
                .setItems(new String[]{getString(R.string.rename_line), getString(R.string.names_delete)},
                        new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int which) {
                                chose[0] = true;
                                if (which == 0) {
                                    openLater(new Runnable() {
                                        @Override public void run() {
                                            renameCode(e.code, e.name, backToList);
                                        }
                                    });
                                    return;
                                }
                                // Asks first: the name, also one typed by hand, is gone for good
                                // (18.11.2026).
                                openLater(new Runnable() {
                                    @Override public void run() {
                                        confirmNameDelete(e, query);
                                    }
                                });
                            }
                        })
                .setNegativeButton(R.string.cancel, null)
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        if (openDialog == d) openDialog = null;
                        scanner.setPaused(false);
                        if (!chose[0]) backTo(d, backToList);
                    }
                })
                .create();
        openDialog = dialog;
        dialog.show();
    }

    /**
     * Deleting one saved name cannot be undone (no backup brings it back, SavedNames.remove), so it
     * asks first, as "Delete all" does; Cancel goes back to the list (18.11.2026).
     */
    private void confirmNameDelete(final SavedNames.Entry e, final String query) {
        scanner.setPaused(true);
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.names_delete)
                .setMessage(getString(R.string.names_delete_q, e.name))
                .setPositiveButton(R.string.names_delete, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        saveFailShown = false;
                        if (!forgetName(e)) return;
                        Toast.makeText(MainActivity.this, R.string.names_deleted, Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        if (openDialog == d) openDialog = null;
                        scanner.setPaused(false);
                        backTo(d, new Runnable() {
                            @Override public void run() {
                                showNames(query);
                            }
                        });
                    }
                })
                .create();
        openDialog = dialog;
        dialog.show();
    }

    /**
     * One saved name deleted on purpose. The list keeps its lines. A learned entry holding the same
     * name (fetchNameLater copies online names into learned entries without one) loses it too, or
     * the next scan would show the deleted name again (18.11.2026); a different name given there
     * stays. A later scan may look the barcode up again.
     */
    private boolean forgetName(SavedNames.Entry e) {
        if (!dropLearnedName(Collections.singletonList(e)) || !names.remove(e.code)) return false;
        lookup.forget(e.code);
        return true;
    }

    /**
     * The learned entries of `gone` lose their names where they are the saved ones; the deposits
     * stay. One write and no backup copy for all of them (19.11.2026, F-007). It stays on the main
     * thread like forgetAll: one write of rules.json (a few hundred short entries) instead of one
     * per name, and the list must not show a deleted name while a thread is still busy.
     */
    private boolean dropLearnedName(List<SavedNames.Entry> gone) {
        Map<String, String> byCode = new HashMap<String, String>();
        for (SavedNames.Entry e : gone) byCode.put(e.code, e.name);
        int changed = rules.dropNames(byCode, nameToLearn(null));
        if (changed > 0) lastCount.rulesChanged();
        return changed >= 0;
    }

    /** Deleting every saved name cannot be undone, so it asks first; list and learned codes stay. */
    private void confirmNamesClear() {
        scanner.setPaused(true);
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.names_delete_all)
                .setMessage(getString(R.string.names_delete_all_q, names.size()))
                .setPositiveButton(R.string.names_delete_all_yes, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        // Learned entries drop their copies of these names too (see forgetName).
                        saveFailShown = false;
                        if (!dropLearnedName(names.newestFirst("")) || names.clear() < 0) return;
                        lookup.forgetAll();
                        Toast.makeText(MainActivity.this, R.string.names_all_deleted, Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        if (openDialog == d) openDialog = null;
                        scanner.setPaused(false);
                    }
                })
                .create();
        openDialog = dialog;
        dialog.show();
    }

    /** Clearing the statistics cannot be undone, so it asks first; the list stays as it is. */
    private void confirmStatsReset() {
        scanner.setPaused(true);
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.stats_reset)
                .setMessage(R.string.stats_reset_q)
                .setPositiveButton(R.string.stats_reset_yes, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        saveFailShown = false;
                        Stats empty = new Stats();
                        empty.generation = stats.generation;
                        empty.clear();
                        if (!store.saveAllDeleted(Stats.FILE, () -> empty.save(store))) return;
                        stats = empty;
                        savedTotal = 0;
                        statsDirty = false;
                        lastCount.statsCleared();
                        Toast.makeText(MainActivity.this, R.string.stats_reset_done, Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        if (openDialog == d) openDialog = null;
                        scanner.setPaused(false);
                    }
                })
                .create();
        openDialog = dialog;
        dialog.show();
    }

    /** The statistics page's content; static so LayoutCheck can measure it in every language. */
    static void buildStats(Context ctx, LinearLayout wrap, Stats stats, int learned, Addon addon,
            boolean sample) {
        float density = ctx.getResources().getDisplayMetrics().density;
        TextView total = new TextView(ctx);
        total.setText(money(stats.totalCents()));
        total.setTextSize(36);
        total.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        total.setTextColor(ctx.getColor(R.color.accent));
        wrap.addView(total);
        String since = stats.since == 0 ? ctx.getString(R.string.stats_since_now)
                : ctx.getString(R.string.stats_since, java.text.DateFormat.getDateInstance(
                        java.text.DateFormat.MEDIUM).format(new java.util.Date(stats.since)));
        wrap.addView(statsText(ctx, since, 13, R.color.text_dim));

        long bottles = stats.bottleCount();
        wrap.addView(statsHeading(ctx, R.string.stats_bottles));
        wrap.addView(statsText(ctx, ctx.getResources().getQuantityString(R.plurals.items, pluralCount(bottles), bottles)
                + "  ·  " + ctx.getString(R.string.stats_split, stats.scanned, stats.byHand), 15, R.color.text));
        wrap.addView(statsBar(ctx, bottles == 0 ? 0 : stats.scanned / (double) bottles));

        wrap.addView(statsHeading(ctx, R.string.stats_per_value));
        if (stats.bottles.isEmpty() && stats.crates.isEmpty()) {
            wrap.addView(statsText(ctx, ctx.getString(R.string.stats_none), 13, R.color.text_dim));
        }
        long most = 1;
        for (long q : stats.bottles.values()) most = Math.max(most, q);
        for (long q : stats.crates.values()) most = Math.max(most, q);
        for (java.util.Map.Entry<Integer, Long> e : stats.bottles.descendingMap().entrySet()) {
            wrap.addView(statsText(ctx, e.getValue() + " × " + money(e.getKey()) + " = "
                    + money(e.getKey() * e.getValue()), 14, R.color.text));
            wrap.addView(statsBar(ctx, e.getValue() / (double) most));
        }
        for (java.util.Map.Entry<Integer, Long> e : stats.crates.descendingMap().entrySet()) {
            wrap.addView(statsText(ctx, e.getValue() + " × " + money(e.getKey()) + " "
                    + ctx.getString(R.string.crate_tag) + " = " + money(e.getKey() * e.getValue()), 14, R.color.text));
            wrap.addView(statsBar(ctx, e.getValue() / (double) most));
        }

        // The last six months, oldest on the left.
        wrap.addView(statsHeading(ctx, R.string.stats_months));
        String[] labels = new String[6];
        long[] values = new long[6];
        String[] shown = new String[6];
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.set(java.util.Calendar.DAY_OF_MONTH, 1);
        c.add(java.util.Calendar.MONTH, -5);
        java.text.SimpleDateFormat name = new java.text.SimpleDateFormat("LLL", Locale.getDefault());
        for (int i = 0; i < 6; i++) {
            Long v = stats.months.get(Stats.month(c.getTimeInMillis()));
            values[i] = v == null ? 0 : v;
            labels[i] = name.format(c.getTime());
            shown[i] = StatsChart.label(values[i]);
            c.add(java.util.Calendar.MONTH, 1);
        }
        wrap.addView(new StatsChart(ctx, labels, values, shown));

        wrap.addView(statsHeading(ctx, R.string.stats_more));
        wrap.addView(statsText(ctx, ctx.getString(R.string.stats_learned, learned), 14, R.color.text));
        addon.addStats(ctx, wrap, sample);
        TextView note = statsText(ctx, ctx.getString(R.string.stats_note), 12, R.color.text_dim);
        note.setPadding(0, (int) (12 * density), 0, (int) (8 * density));
        wrap.addView(note);
    }

    private static TextView statsHeading(Context ctx, int text) {
        TextView t = statsText(ctx, ctx.getString(text), 14, R.color.accent);
        t.setPadding(0, (int) (14 * ctx.getResources().getDisplayMetrics().density), 0, 0);
        return t;
    }

    static TextView statsText(Context ctx, String text, int sp, int color) {
        TextView t = new TextView(ctx);
        t.setText(text);
        t.setTextSize(sp);
        t.setTextColor(ctx.getColor(color));
        return t;
    }

    /** A thin track filled to `share` — the statistics page's bars. */
    private static View statsBar(Context ctx, double share) {
        float density = ctx.getResources().getDisplayMetrics().density;
        android.graphics.drawable.GradientDrawable track = new android.graphics.drawable.GradientDrawable();
        track.setColor(ctx.getColor(R.color.surface_high));
        track.setCornerRadius(5 * density);
        android.graphics.drawable.GradientDrawable fill = new android.graphics.drawable.GradientDrawable();
        fill.setColor(ctx.getColor(R.color.accent));
        fill.setCornerRadius(5 * density);
        android.graphics.drawable.ClipDrawable clip = new android.graphics.drawable.ClipDrawable(
                fill, android.view.Gravity.START, android.graphics.drawable.ClipDrawable.HORIZONTAL);
        clip.setLevel((int) Math.round(Math.max(0, Math.min(1, share)) * 10000));
        View v = new View(ctx);
        v.setBackground(new android.graphics.drawable.LayerDrawable(
                new android.graphics.drawable.Drawable[]{track, clip}));
        v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                (int) (10 * density));
        lp.topMargin = (int) (4 * density);
        lp.bottomMargin = (int) (6 * density);
        v.setLayoutParams(lp);
        return v;
    }

    /**
     * The language heading in the app's language, German, English and the phone's language, without
     * repeats ("Dil · Sprache · Language"), so it can be found again after picking a language one
     * cannot read. German is always there because the app is for German deposit.
     */
    private String languageHeading() {
        java.util.LinkedHashSet<String> words = new java.util.LinkedHashSet<String>();
        words.add(getString(R.string.settings_language));
        words.add(wordIn(Locale.GERMAN));
        words.add(wordIn(Locale.ENGLISH));
        // Not Resources.getSystem(): from Android 13 on it carries the app's own language too.
        LocaleListCompat phone = androidx.core.app.LocaleManagerCompat.getSystemLocales(this);
        if (!phone.isEmpty()) words.add(wordIn(phone.get(0)));
        return android.text.TextUtils.join(" · ", words);
    }

    private String wordIn(Locale locale) {
        android.content.res.Configuration c = new android.content.res.Configuration(getResources().getConfiguration());
        c.setLocale(locale);
        return createConfigurationContext(c).getString(R.string.settings_language);
    }

    private TextView heading(int text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(getColor(R.color.accent));
        t.setTextSize(14);
        t.setPadding(0, (int) (10 * getResources().getDisplayMetrics().density), 0, 0);
        return t;
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putBoolean("reopen_settings", reopenSettings);
    }

    /** The barcode the extra source counted behind the window that is open now, or null. */
    private String countedBehind;

    /** Follow-up windows asked for and not open yet; a window that comes on its own lets them go first. */
    private int opening;

    /**
     * Opens a follow-up window only once the current one is really gone. Started straight from a
     * button handler, the closing window keeps the touch input and the new one looks frozen.
     */
    private void openLater(final Runnable open) {
        if (pageCheck != null) return; // the page check opens every window itself
        // A window closed by onPause opens nothing: when the app is left, everything closes (F-004).
        if (leaving) return;
        opening++;
        listView.postDelayed(new Runnable() {
            @Override public void run() {
                opening--;
                // The user was quicker and opened another window: never two on top of each other, or
                // the camera counts behind the lower one once the upper one closes (21.12.2026).
                if (windowOpen()) return;
                if (!leaving && !isFinishing() && !isDestroyed()) open.run();
            }
        }, 150);
    }

    /**
     * For a window that comes on its own (a file finished loading): waits until no other window is
     * open and no barcode is being looked up. Dropped when the app is left meanwhile; nothing was changed then, the file can be picked again.
     */
    private void showWhenFree(final Runnable open) {
        listView.postDelayed(new Runnable() {
            @Override public void run() {
                if (!mayShow()) return;
                if (windowOpen() || opening > 0 || checking != null) showWhenFree(open);
                else open.run();
            }
        }, 200);
    }

    private boolean windowOpen() {
        return openDialog != null && openDialog.isShowing();
    }

    /** A window may open now: the app is in front and not ending (F-004, F-005). */
    private boolean mayShow() {
        return resumed && !isFinishing() && !isDestroyed();
    }

    // --- page check ----------------------------------------------------------

    /**
     * The windows LayoutCheck cannot build on its own, measured as the app really shows them:
     * each one opened, its texts asked whether they fit (LayoutCheck.walk), closed again. One
     * run per language and font size 1.0 and 1.3; between runs the screen is rebuilt, the
     * progress waits in PAGE_CHECK_FILE ("step problems original-languages"). Nothing is counted
     * or saved; at the end the app's language is what it was. Results: adb logcat -s PfandLayout
     */
    private static final String PAGE_CHECK_FILE = "pagecheck.txt";
    private static final float[] PAGE_CHECK_SCALES = {1.0f, 1.3f};
    /** The saved progress while a page check runs, else null. */
    private String[] pageCheck;

    @Override protected void attachBaseContext(Context base) {
        // Below Android 12 the system keeps no per-app night mode: the saved design is handed to
        // AppCompat at every start (F-002, 19.11.2026), here, before AppCompat builds this screen's
        // resources. Set later in onCreate, AppCompat changed them there and laid the app theme
        // over the black overlay again: "Black" came up dark grey (re-audit 28.11.2026, F-008).
        applySavedNightMode(base);
        String[] check = readPageCheck(base);
        if (check != null) {
            android.content.res.Configuration c = new android.content.res.Configuration();
            c.fontScale = PAGE_CHECK_SCALES[Integer.parseInt(check[0]) % PAGE_CHECK_SCALES.length];
            base = base.createConfigurationContext(c);
        }
        super.attachBaseContext(base);
        pageCheck = check;
    }

    private static String[] readPageCheck(Context ctx) {
        // A bad progress file must not prevent a normal start (C-024).
        return LayoutCheck.readProgress(new java.io.File(ctx.getFilesDir(), PAGE_CHECK_FILE),
                LANGUAGES, PAGE_CHECK_SCALES.length);
    }

    /** Sets language and font size for run {@code step} and rebuilds the screen; past the last, ends. */
    private void pageCheckNext(int step, int problems, String original) {
        if (step >= LANGUAGES.length * PAGE_CHECK_SCALES.length) {
            store.delete(PAGE_CHECK_FILE);
            pageCheck = null;
            android.util.Log.i(LayoutCheck.TAG, "page check done: " + problems + " problem(s) in " + LANGUAGES.length
                    + " languages at font scale 1.0 and 1.3");
            // "" is the phone's own language; forLanguageTags("") would pick a language of its own.
            LocaleListCompat back = original.isEmpty() ? LocaleListCompat.getEmptyLocaleList()
                    : LocaleListCompat.forLanguageTags(original);
            // A new language rebuilds the screen by itself; calling recreate() as well raced it and
            // the old language stayed on screen.
            if (!back.equals(AppCompatDelegate.getApplicationLocales())) AppCompatDelegate.setApplicationLocales(back);
            else recreate();
            return;
        }
        store.write(PAGE_CHECK_FILE, step + " " + problems + " " + original);
        LocaleListCompat want = LocaleListCompat.forLanguageTags(LANGUAGES[step / PAGE_CHECK_SCALES.length]);
        if (!want.equals(AppCompatDelegate.getApplicationLocales())) AppCompatDelegate.setApplicationLocales(want);
        else recreate(); // same language, other font size
    }

    private void pageCheckRun() {
        // A run cut short leaves a late call on a screen already rebuilt (W F-010).
        if (pageCheck == null || isFinishing() || isDestroyed()) return;
        final int step = Integer.parseInt(pageCheck[0]);
        final int[] problems = {Integer.parseInt(pageCheck[1])};
        final String original = pageCheck[2];
        final String where = LANGUAGES[step / PAGE_CHECK_SCALES.length] + " x"
                + PAGE_CHECK_SCALES[step % PAGE_CHECK_SCALES.length] + " ";
        // A sample entry for the saved-name menu: shown only, never saved (18.11.2026).
        final SavedNames.Entry sample = new SavedNames.Entry("4000000000006", getString(R.string.name_field),
                true, System.currentTimeMillis());
        final boolean[] seeded = {false};
        final List<String> names = new ArrayList<String>(java.util.Arrays.asList("disclaimer", "howto",
                "pfand", "settings", "stats", "learned", "contribute", "names", "names-entry", "names-delete", "names-clear",
                "about", "licenses", "privacy", "guide", "crates", "quick-qty", "quick-qty-error", "type-code",
                "type-code-error",
                "check-known", "check-unknown", "map-choice", "history", "history-delete",
                "backup-preview", "backup-nothing", "backup-error"));
        final List<Runnable> pages = new ArrayList<Runnable>(java.util.Arrays.asList(
                new Runnable() { @Override public void run() { showDisclaimer(); } },
                new Runnable() { @Override public void run() { showHowTo(); } },
                new Runnable() { @Override public void run() { showPfand(); } },
                new Runnable() { @Override public void run() { showSettings(); } },
                new Runnable() { @Override public void run() { showStats(); } },
                new Runnable() { @Override public void run() { showLearned(); } },
                new Runnable() { @Override public void run() { showContribute(contributeSample()); } },
                // A sample in the list, so its search field and "Delete all" are measured too, also
                // on a phone without saved names; in memory only (F-029, 19.11.2026).
                new Runnable() { @Override public void run() { seeded[0] = MainActivity.this.names.addSample(sample); showNames(""); } },
                new Runnable() { @Override public void run() { nameEntry(sample, ""); } },
                new Runnable() { @Override public void run() { confirmNameDelete(sample, ""); } },
                new Runnable() { @Override public void run() { confirmNamesClear(); } },
                new Runnable() { @Override public void run() { showAbout(); } },
                new Runnable() { @Override public void run() { showLicenses(); } },
                new Runnable() { @Override public void run() { showPrivacy(); } },
                new Runnable() { @Override public void run() { guideByHand(); } },
                new Runnable() { @Override public void run() { showCrates(); } },
                // The quick quantity picker, also with its error line (FEAT-009, 25.11.2026).
                new Runnable() { @Override public void run() { showQuickQuantity(DepositRules.REUSABLE_SMALL, false); } },
                new Runnable() { @Override public void run() { showQuickQuantity(DepositRules.SINGLE_USE, true); } },
                new Runnable() { @Override public void run() { typeCode(null); } },
                // A wrong check digit: the window with its error text (18.11.2026).
                new Runnable() { @Override public void run() { typeCode("4000000000007"); } },
                // Check only mode: a known and an unknown answer, and the map choice (25.11.2026).
                new Runnable() { @Override public void run() { showCheckResult("4000000000006",
                        new DepositRules.Rule(DepositRules.SINGLE_USE, getString(R.string.name_field), true, true), getString(R.string.name_field)); } },
                new Runnable() { @Override public void run() { showCheckResult("4000000000013", null, null); } },
                new Runnable() { @Override public void run() { showMapChoice(); } },
                // The return history with sample rows (in memory only), and its delete question (26.11.2026).
                new Runnable() { @Override public void run() { showHistory(historySample()); } },
                new Runnable() { @Override public void run() { confirmHistoryDelete(); } },
                // Learned barcodes from a file (19.11.2026, G347): a sample preview with both choices
                // and five different amounts, one where all is known, the longest refusal.
                new Runnable() { @Override public void run() { showBackupPreview(backupSample(true)); } },
                new Runnable() { @Override public void run() { showBackupPreview(backupSample(false)); } },
                new Runnable() { @Override public void run() { showBackupError(LearnedBackup.NEWER); } }));
        if (addon.settingsLabel() != 0) {
            int at9 = names.indexOf("about");    // the private build's page comes right before "about"
            names.add(at9, "addon-settings");
            pages.add(at9, new Runnable() { @Override public void run() { addon.showSettings(); } });
        }
        final int[] at = {0};
        final Runnable[] next = {null};
        next[0] = new Runnable() {
            @Override public void run() {
                if (isFinishing() || isDestroyed()) return;
                if (pageCheck == null) {
                    if (seeded[0]) MainActivity.this.names.dropSample(sample);
                    return;
                }
                if (openDialog != null) {
                    AlertDialog shown = openDialog;
                    problems[0] += LayoutCheck.walk(shown.getWindow().getDecorView(), where + names.get(at[0] - 1));
                    shown.dismiss();
                    openDialog = null;
                } else if (at[0] > 0) {
                    android.util.Log.w(LayoutCheck.TAG, where + names.get(at[0] - 1) + ": window did not open");
                    problems[0]++;
                }
                if (seeded[0] && at[0] > 0 && "names-clear".equals(names.get(at[0] - 1))) {
                    MainActivity.this.names.dropSample(sample);   // its pages are done: the sample goes again
                    seeded[0] = false;
                }
                if (at[0] == pages.size()) {
                    if (seeded[0]) MainActivity.this.names.dropSample(sample);
                    pageCheckNext(step + 1, problems[0], original);
                    return;
                }
                pages.get(at[0]++).run();
                listView.postDelayed(next[0], 700);
            }
        };
        next[0].run();
    }

    /** A preview for the page check, in memory only: with new and different entries, or only same ones. */
    private LearnedBackup.Preview backupSample(boolean full) {
        LearnedBackup.Preview p = new LearnedBackup.Preview();
        String name = getString(R.string.name_field);
        p.same.put("4000000000006", new DepositRules.Rule(DepositRules.SINGLE_USE, name, true));
        if (!full) return p;
        p.fresh.put("4000000000013", new DepositRules.Rule(DepositRules.REUSABLE, name, true));
        for (int i = 0; i < 6; i++) {
            String code = "40000000001" + i + "0";
            p.differ.put(code, new DepositRules.Rule(DepositRules.CRATE, name, true, true));
            p.mine.put(code, new DepositRules.Rule(DepositRules.REUSABLE_SMALL, name, true));
        }
        return p;
    }

    private void showNoDeposit(final String code, String name, final boolean fromCamera) {
        feedback(NO_DEPOSIT);
        if (openDialog != null && openDialog.isShowing()) return;
        if (!mayShow()) return;
        scanner.setPaused(true);
        String shown = shownForDialog(code, name);
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.no_deposit_title)
                .setMessage(shown + "\n\n" + getString(R.string.no_deposit_toast))
                .setPositiveButton(R.string.ok, null)
                .setNegativeButton(R.string.change_this, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        openLater(new Runnable() {
                            @Override public void run() {
                                askAboutNewCode(code, fromCamera);
                            }
                        });
                    }
                })
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        if (openDialog == d) openDialog = null;
                        scanner.setPaused(false);
                        scanner.counted(code); // still in view it opened this window again at once
                    }
                })
                .create();
        openDialog = dialog;
        dialog.show();
    }

    /**
     * Fills in a proper product name once the network answers; never blocks the count. An answer
     * reaching a screen that was rebuilt meanwhile (language, design) is dropped: its lists are
     * the old ones, and saving them would undo what the new screen learned since.
     */
    private void fetchNameLater(final String code) {
        SavedNames.Entry saved = names.get(code);
        if (saved != null) {               // kept on the phone: no request for it (18.11.2026)
            names.touch(code);
            nameArrived(code, saved.name);
            return;
        }
        lookup.lookup(code, new ProductLookup.Callback() {
            @Override public void onName(String forCode, String name) {
                if (isDestroyed()) return;
                // Keep the user's current name on the row and in learned rules too (C-016).
                nameArrived(forCode, names.rememberAnswer(forCode, name));
            }
        });
    }

    /**
     * The list lines of `code` take `name`; a learned entry without a name of its own too, also when
     * the line had the name before (from the saved names) or is gone. With a name of its own nothing changes.
     */
    private void nameArrived(String code, String name) {
        DepositRules.Rule r = rules.isLearned(code) ? rules.lookup(code) : null;
        if (r != null && hasName(r.name)) return; // taught with a name: that one stays, on the row too
        boolean row = session.renameCode(code, name);
        // Not while "Undo last" waits to take a lesson back (lessonAfterSave): it must find it unchanged.
        if (r != null && hasName(name) && lessonAfterSave == null) rules.learn(code, r.cents, nameToLearn(name), r.crate);
        if (row) {
            saveCount();
            refresh();
        }
    }

    // --- counting ----------------------------------------------------------

    /**
     * The picture questions without a barcode — for a bottle whose code will not scan or is
     * torn off. The answer is counted like the +0,xx€ buttons; nothing is learned.
     */
    private void guideByHand() {
        if (openDialog != null && openDialog.isShowing()) return;
        if (blockedByCheck()) return;
        scanner.setPaused(true);
        LinearLayout host = new LinearLayout(this);
        host.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        host.setPadding(pad, pad / 2, pad, pad / 2);
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(host);
        final AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.guide_title)
                .setView(scroll)
                .setNegativeButton(R.string.cancel, null)
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        if (openDialog == d) openDialog = null;
                        scanner.setPaused(false);
                    }
                })
                .create();
        final boolean[] answered = {false};
        DepositGuide guide = new DepositGuide(this, host, new DepositGuide.Listener() {
            @Override public void onChosen(int cents) {
                if (answered[0]) return; // a second tap before the window is gone: one bottle
                answered[0] = true;
                if (cents == DepositRules.NONE) {
                    Toast.makeText(MainActivity.this, R.string.no_deposit_toast, Toast.LENGTH_SHORT).show();
                } else {
                    addByHand(cents);
                }
                dialog.dismiss();
            }
            @Override public void onLeave() {
                dialog.dismiss();
            }
        });
        guide.start();
        openDialog = dialog;
        dialog.show();
    }

    private void addByHand(int cents) {
        addByHand(cents, 1);
    }

    /** `qty` bottles of one deposit in one count: "Undo last" takes them back together. */
    private void addByHand(int cents, int qty) {
        if (blockedByCheck()) return;
        String name = cents == DepositRules.SINGLE_USE
                ? getString(R.string.manual_25) : getString(R.string.manual_8);
        add("manual-" + cents, name, cents, qty, false, CountSession.HAND, false);
    }

    /**
     * Long press on a deposit button: the quick quantity picker. TalkBack announces the long press
     * as "Add several" instead of the generic "double tap and hold" (FEAT-009).
     */
    private void quickQuantityOn(int id, final int cents) {
        View b = findViewById(id);
        b.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                showQuickQuantity(cents, false);
                return true;
            }
        });
        b.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.addAction(new android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(
                        android.view.accessibility.AccessibilityNodeInfo.ACTION_LONG_CLICK,
                        getString(R.string.q_long_press)));
            }
        });
    }

    /** `sampleError`: page check only, shows the error line. */
    private void showQuickQuantity(final int cents, boolean sampleError) {
        if (openDialog != null && openDialog.isShowing()) return;
        if (blockedByCheck()) return;
        scanner.setPaused(true);
        LinearLayout host = new LinearLayout(this);
        host.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        host.setPadding(pad, pad / 2, pad, pad / 2);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(host);
        final AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.q_title_fmt, money(cents)))
                .setView(scroll)
                .setNegativeButton(R.string.cancel, null)
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        if (openDialog == d) openDialog = null;
                        scanner.setPaused(false);
                    }
                })
                .create();
        QuickQuantity picker = new QuickQuantity(this, host, new QuickQuantity.Listener() {
            @Override public void onQuantity(int quantity) {
                addByHand(cents, quantity);
                dialog.dismiss();
            }
        });
        picker.show(sampleError); // before the window is shown, or its field gets no keyboard (see showCrates)
        openDialog = dialog;
        dialog.show();
    }

    /**
     * Lines the app names itself (bottles by hand, the empty crate, preset crates) keep the name of
     * the language they were counted in. After a language change they get the new language's name,
     * unless the user renamed them: a name none of the app's languages would give is left alone.
     */
    private boolean renameBuiltInLines() {
        List<Context> languages = null;
        boolean changed = false;
        for (CountSession.Line l : session.lines()) {
            // A barcode still without a name: "Unknown product" (or "Crate") in the new language.
            if (isBarcode(l.code) && (isPlaceholder(l.name) || (l.crate && isCrateStandIn(l.name)))) {
                String now = standIn(l.crate);
                if (!now.equals(l.name)) {
                    l.name = now;
                    changed = true;
                }
                continue;
            }
            String now = builtInName(this, l.code, Locale.getDefault());
            if (now == null || now.equals(l.name)) continue;
            if (languages == null) {
                languages = new ArrayList<Context>();
                for (String tag : LANGUAGES) languages.add(inLanguage(this, tag));
            }
            for (Context c : languages) {
                Locale locale = c.getResources().getConfiguration().getLocales().get(0);
                if (sameWords(l.name, builtInName(c, l.code, locale))) {
                    l.name = now;
                    changed = true;
                    break;
                }
            }
        }
        if (changed) saveCount();
        return changed;
    }

    /** Equal apart from how numbers are written: a phone's region says "0,5 l" where the language alone says "0.5 l". */
    static boolean sameWords(String a, String b) {
        return a != null && b != null && plainNumbers(a).equals(plainNumbers(b));
    }

    private static String plainNumbers(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isDigit(c)) b.append((char) ('0' + Character.digit(c, 10)));
            else b.append(c == '.' || c == '\u066B' ? ',' : c); // U+066B: the Arabic decimal mark
        }
        return b.toString();
    }

    /**
     * Once, after the update that fixed it (F-013, decided 19.11.2026): saved names the lookup
     * built with the size twice ("…, 1,5 l, 1,5 l") lose the second, and "&quot;" becomes the
     * quotation mark (SavedNames.repairNames); lines on the list and learned entries follow only
     * where they carry exactly such a name. Names the user typed stay. Finds nothing the next time,
     * so it simply runs at every start. True when the list changed.
     */
    private boolean repairNames() {
        Map<String, String[]> fixed = names.repairNames();
        if (fixed.isEmpty()) return false;
        boolean listChanged = false;
        for (Map.Entry<String, String[]> e : fixed.entrySet()) {
            String code = e.getKey(), old = e.getValue()[0], now = e.getValue()[1];
            listChanged |= session.renameExact(code, old, now);
            DepositRules.Rule r = rules.isLearned(code) ? rules.lookup(code) : null;
            if (r != null && old.equals(r.name)) rules.learn(code, r.cents, nameToLearn(now), r.crate);
        }
        if (listChanged) saveCount();
        android.util.Log.i(Store.TAG, "names repaired: " + fixed.size());
        return listChanged;
    }

    /** The User-Agent of the look-ups names the real version (F-029, 19.11.2026). */
    private static void nameVersion(Context ctx) {
        try {
            ProductLookup.version = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
            // keeps the version written in ProductLookup
        }
    }

    /** The name the app gives a line of `code` in the language of `c`; null for a barcode or an own crate. */
    private static String builtInName(Context c, String code, Locale locale) {
        if (code.startsWith("manual-")) {
            return c.getString(code.equals("manual-" + DepositRules.SINGLE_USE)
                    ? R.string.manual_25 : R.string.manual_8);
        }
        if (code.equals("crate")) return c.getString(R.string.crate_name);
        if (code.startsWith("pack:")) {
            for (CrateSheet.Pack p : CrateSheet.presets(c)) {
                if (code.equals("pack:" + p.key)) return p.label(locale);
            }
        }
        return null;
    }

    /**
     * `qty` bottles (or crates) of one kind; the list, the statistics and the feedback in one go.
     * `origin` (CountSession.LEARNED …) is where the amount came from, shown on the row.
     */
    private void add(String code, String name, int cents, int qty, boolean crate, String origin, boolean fromCamera) {
        if (rowFull(code, cents, qty, crate)) return; // "Undo last" keeps the count before (C-027)
        lastCount.start();
        add(code, name, cents, qty, crate, origin, fromCamera, null);
    }

    /**
     * As above, without starting a new count for "Undo last": the part that completes one (a
     * full crate's bottles after its crate). `what` names the count in the notices and in "Undo
     * last"; null for "qty × name". `fromCamera`: read by the camera, for the statistics (F-010).
     */
    private void add(String code, String name, int cents, int qty, boolean crate, String origin, boolean fromCamera,
                     String what) {
        add(code, name, cents, qty, crate, origin, fromCamera, what, cents, crate, Stats.month(System.currentTimeMillis()));
    }

    /**
     * As above; `noticeCents` and `noticeCrate` are what the notice, TalkBack and the tone tell:
     * for a full crate its whole amount and the crate tone, not one bottle's. Of several at once
     * the tone tells the kind, the notice and TalkBack what they come to: "6 × … · 1,50€".
     */
    private void add(String code, String name, int cents, int qty, boolean crate, String origin, boolean fromCamera,
                     String what, int noticeCents, boolean noticeCrate, String month) {
        // A stand-in goes in as no name, so it never replaces a real one already on the row;
        // the row gets today's stand-in only when it has no real name.
        justCounted = session.add(code, hasName(name) ? name : null, cents, qty, crate, origin,
                month, fromCamera, stats.generation, this::hasName);
        if (justCounted == null) {
            quantityLimit();
            return;
        }
        if (!hasName(justCounted.name)) justCounted.name = standIn(crate);
        String shown = justCounted.name;
        statsDirty = true;
        stats.count(fromCamera, crate, cents, qty, month);
        lastCount.part(code, cents, qty, crate, fromCamera, month);
        boolean named = what != null;   // a full crate names itself: a late name does not change it (F-011)
        int toldCents = named ? noticeCents : noticeCents * qty;
        if (what == null) what = qty > 1 ? qty + " × " + shown : shown;
        lastCount.done(session, what, named);
        resetEnds = true;
        feedback(COUNTED, noticeCents, noticeCrate); // first: a slow phone writes the files for a while
        saveCount();
        refresh();
        listView.setSelection(oldestFirst ? adapter.getCount() - 1 : 0);
        listView.removeCallbacks(fadeJustCounted);
        listView.postDelayed(fadeJustCounted, 2500);
        showScanned(what, toldCents);
        speak(getString(R.string.say_counted, what, money(toldCents), money(session.totalCents())));
    }

    /** A barcode is a string of digits; the buttons' lines are "manual-…", "crate", "pack:…". */
    private static boolean isBarcode(String code) {
        return CountSession.isNumber(code);
    }

    // Keep each edit in its original month and input category (C-011).
    private void countStats(List<CountSession.Booking> pieces, boolean crate, int cents, int sign) {
        statsDirty |= stats.adjust(pieces, crate, cents, sign);
    }

    private boolean rowFull(String code, int cents, int qty, boolean crate) {
        if (session.fits(code, cents, qty, crate)) return false;
        quantityLimit();
        return true;
    }

    private boolean statsDirty;
    private long savedTotal;

    /** A new count was made: the reset before it can be undone until that count is on the disk (C-001). */
    private boolean resetEnds;
    /** The lesson of a count taken back whose save failed: it follows once the list is saved. */
    private Runnable lessonAfterSave;

    private boolean saveCount() {
        if (!writeCount()) return false;
        if (resetEnds) {
            resetEnds = false;
            // Taken back before it ever reached the disk: nothing was counted since the reset, and the
            // cleared list can still come back.
            if (!session.isEmpty()) {
                store.delete(UNDO_FILE);
                history.finishReset(store);
            }
        }
        Runnable lesson = lessonAfterSave;
        lessonAfterSave = null;
        if (lesson != null) lesson.run();
        return true;
    }

    // Save once per complete action, including a full crate and its bottles (C-007).
    private boolean writeCount() {
        if (!statsDirty) return session.saveIfChanged(store);
        long total = stats.totalCents();
        return Store.saveCount(savedTotal, total, () -> session.saveIfChanged(store), () -> {
            if (!stats.save(store)) return false;
            savedTotal = total;
            statsDirty = false;
            return true;
        });
    }

    /**
     * "+Crate": the crate deposit, one empty crate, a full crate with its bottles, own packs and
     * "help me decide", all in one window (CrateSheet). Counting closes it.
     */
    private void showCrates() {
        if (openDialog != null && openDialog.isShowing()) return;
        if (blockedByCheck()) return;
        scanner.setPaused(true);
        LinearLayout host = new LinearLayout(this);
        host.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        host.setPadding(pad, pad / 2, pad, pad / 2);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(host);
        final AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.c_title)
                .setView(scroll)
                .setNegativeButton(R.string.close, null)
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        if (openDialog == d) openDialog = null;
                        scanner.setPaused(false);
                    }
                })
                .create();
        CrateSheet sheet = new CrateSheet(this, store, host, new CrateSheet.Listener() {
            @Override public void onEmptyCrate(int crateCents) {
                add("crate", getString(R.string.crate_name), crateCents, 1, true, CountSession.CRATE, false);
                dialog.dismiss();
            }

            @Override public void onFullCrate(CrateSheet.Pack pack, int bottleCents, int crateCents) {
                String month = Stats.month(System.currentTimeMillis());
                if (rowFull("pack:" + pack.key, bottleCents, pack.bottles, false)
                        || (crateCents > 0 && rowFull("crate", crateCents, 1, true))) {
                    dialog.dismiss(); // as after an empty crate: its buttons take one tap only
                    return;
                }
                lastCount.start(); // crate and bottles are one count, taken back together
                if (crateCents > 0) {
                    session.add("crate", getString(R.string.crate_name), crateCents, 1,
                            true, CountSession.CRATE, month, false, stats.generation, MainActivity.this::hasName);
                    statsDirty = true;
                    stats.count(false, true, crateCents, 1, month);
                    lastCount.part("crate", crateCents, 1, true, false, month);
                }
                // The bottles of a full crate count as "crate" too: their amount comes from that window.
                // Notice, TalkBack and tone tell the whole crate, with the crate's plain beep (W F-008).
                add("pack:" + pack.key, pack.label(), bottleCents, pack.bottles, false, CountSession.CRATE, false,
                        fullCrateName(pack), pack.bottles * bottleCents + Math.max(0, crateCents), true, month);
                dialog.dismiss();
            }
        });
        // Filled first: a window without a text field when it is shown never gets the keyboard, not
        // even for fields added later (AppCompat's AlertController; 25.12.2026).
        sheet.showMain();
        openDialog = dialog;
        dialog.show();
    }

    /**
     * A full crate in one name: "Crate Beer (20 × 0,5 l)", "Kasten Bier (20 × 0,5 l)" (wording
     * chosen 19.11.2026). It says the crate came with the bottles, and the bottle count only
     * once (F-011: it read "20 × Beer · 20 × 0,5 l"). An own pack has no size: its bottle count.
     */
    private String fullCrateName(CrateSheet.Pack pack) {
        String size = pack.size(Locale.getDefault());
        if (size == null) size = getResources().getQuantityString(R.plurals.items, pack.bottles, pack.bottles);
        return getString(R.string.full_crate_fmt, pack.name, size);
    }

    /** Names what was just counted, right where the eyes are — then back to the aiming hint. */
    private void showScanned(String name, int cents) {
        hintView.setText(getString(R.string.scanned_fmt, name, money(cents)));
        hintView.removeCallbacks(resetHint);
        hintView.postDelayed(resetHint, 2500);
    }

    private final Runnable resetHint = new Runnable() {
        @Override public void run() {
            if (cameraMissingShown) cameraMissing(); // a bottle added by hand: the notice comes back
            else if (cameraProblem) hintView.setText(R.string.camera_failed); // still broken
            else hintView.setText(R.string.aim_hint);
        }
    };

    /** What a scan came to, told apart by ear and by hand without looking at the screen. */
    private static final int COUNTED = 0, NO_DEPOSIT = 1, UNKNOWN = 2;

    /** Counted: one short beep and buzz. No deposit: two. Unknown, a question follows: one long. */
    /**
     * "1" once sounds are switched on in Settings; missing means off, for everyone alike. Not on
     * by itself with a screen reader: the beeps talked over TalkBack's announcements.
     */
    private static final String SOUND_FILE = "sound.txt";

    private boolean soundsOn() {
        String v = store.read(SOUND_FILE);
        return v != null && v.trim().equals("1");
    }

    /** soundsOn() as read at the start or set in Settings since: no file is read for every count. */
    private boolean sounds;
    private boolean toneRefused;

    /** Made only when sounds are on; null where the phone refuses it, the app works without the beep. */
    private ToneGenerator tone() {
        if (tone == null && !toneRefused && !isDestroyed()) {
            try {
                tone = new ToneGenerator(AudioManager.STREAM_MUSIC, 70);
            } catch (RuntimeException e) {
                toneRefused = true;
            }
        }
        return tone;
    }

    /** Vibration always; the three sounds only when soundsOn(). */
    private void feedback(int kind) {
        feedback(kind, 0, false);
    }

    /**
     * A count also tells its deposit by ear (FEAT-005, 25.11.2026): three rising two-tone beeps for
     * 8, 15 and 25 ct, the plain beep for crates and other amounts.
     */
    private void feedback(int kind, int cents, boolean crate) {
        if (sounds && tone() != null) {
            try {
                if (kind == NO_DEPOSIT) tone.startTone(ToneGenerator.TONE_PROP_BEEP2, 250);
                else if (kind == UNKNOWN) tone.startTone(ToneGenerator.TONE_PROP_BEEP, 400);
                else {
                    switch (FastCount.toneTier(cents, crate)) {
                        case FastCount.TIER_8: tone.startTone(ToneGenerator.TONE_DTMF_1, 90); break;
                        case FastCount.TIER_15: tone.startTone(ToneGenerator.TONE_DTMF_5, 90); break;
                        case FastCount.TIER_25: tone.startTone(ToneGenerator.TONE_DTMF_9, 90); break;
                        default: tone.startTone(ToneGenerator.TONE_PROP_BEEP, 90);
                    }
                }
            } catch (RuntimeException ignored) {
            }
        }
        if (kind == NO_DEPOSIT) vibrate(VibrationEffect.createWaveform(new long[]{0, 35, 90, 35}, -1));
        else if (kind == UNKNOWN) vibrate(VibrationEffect.createOneShot(250, VibrationEffect.DEFAULT_AMPLITUDE));
        else buzz();
    }

    private void buzz() {
        vibrate(VibrationEffect.createOneShot(35, VibrationEffect.DEFAULT_AMPLITUDE));
    }

    private void vibrate(VibrationEffect effect) {
        if (vibrator != null && vibrator.hasVibrator()) {
            try {
                vibrator.vibrate(effect);
            } catch (RuntimeException ignored) {
                vibrator = null; // a refused buzz must never cost a scan
            }
        }
    }

    /** True while a screen reader (TalkBack) is on: then the app speaks what others see. */
    private boolean screenReaderOn() {
        android.view.accessibility.AccessibilityManager am =
                (android.view.accessibility.AccessibilityManager) getSystemService(ACCESSIBILITY_SERVICE);
        return am != null && am.isEnabled() && am.isTouchExplorationEnabled();
    }

    /** Says a line through the screen reader; without one nothing happens. */
    @SuppressWarnings("deprecation")
    private void speak(String text) {
        if (screenReaderOn()) hintView.announceForAccessibility(text);
    }

    /** The 13 digits help sighted users compare with the label; read aloud they are only noise. */
    private String shownForDialog(String code, String name) {
        boolean hasName = name != null && !name.isEmpty();
        if (screenReaderOn()) return hasName ? name : getString(R.string.unknown_product);
        return hasName ? name + "\n" + code : code;
    }

    /** What each button's picture and words were made from last, see picture(). */
    private final Map<TextView, String> pictured = new HashMap<TextView, String>();

    /** withIcon() for a button set at every refresh: made anew only when icon, words or letter size changed. */
    private void picture(TextView v, int icon, String label) {
        String now = icon + " " + v.getTextSize() + " " + label;
        if (now.equals(pictured.put(v, now))) v.setContentDescription(label);
        else withIcon(v, icon, label);
    }

    private void refresh() {
        refreshHead();
        adapter.notifyDataSetChanged();
    }

    /** Everything around the list: total, counts and buttons. */
    private void refreshHead() {
        totalView.setText(money(session.totalCents()));
        String breakdown = session.breakdown(getString(R.string.crate_tag));
        breakdownView.setText(breakdown);
        breakdownView.setVisibility(breakdown.isEmpty() ? View.GONE : View.VISIBLE);
        countView.setText(countText());
        shareButton.setVisibility(session.isEmpty() ? View.GONE : View.VISIBLE);
        sortButton.setVisibility(session.lines().size() < 2 ? View.GONE : View.VISIBLE);
        picture(sortButton, R.drawable.ic_b_sort, getString(oldestFirst ? R.string.sort_oldest : R.string.sort_newest));
        // Red text while it clears the list; the plain button colour while it only brings a cleared list back.
        boolean undo = session.isEmpty() && store.exists(UNDO_FILE);
        picture(resetButton, undo ? R.drawable.ic_b_undo : R.drawable.ic_b_trash,
                getString(undo ? R.string.btn_undo_reset : R.string.btn_reset));
        // From its neighbour: the layout already draws this button red.
        if (resetPlain == null) resetPlain = undoButton.getTextColors();
        if (undo) resetButton.setTextColor(resetPlain);
        else resetButton.setTextColor(getColor(R.color.bad));
        // "Undo last" is there while the list has lines (an empty list may need the room for
        // "Undo reset"), and usable only while the last count is the last change (18.11.2026).
        padRow(findViewById(android.R.id.content), !session.isEmpty());
        boolean canUndo = lastCount.available(session);
        picture(undoButton, R.drawable.ic_b_undo, getString(R.string.btn_undo_last));
        undoButton.setEnabled(canUndo);
        dimIcon(undoButton, !canUndo);
        if (canUndo) undoButton.setContentDescription(getString(R.string.btn_undo_last) + ": " + lastCount.label(session));
    }

    /**
     * The bottom row: "Not sure?", "Undo last" and "Reset", or without "Undo last" the two halves
     * as before. The long "Not sure?" texts (tr, uk) keep the wider share. Also used by LayoutCheck.
     */
    static void padRow(View root, boolean undoShown) {
        View guide = root.findViewById(R.id.guide), undo = root.findViewById(R.id.undo_last),
                reset = root.findViewById(R.id.reset);
        if (guide == null || undo == null || reset == null) return;
        undo.setVisibility(undoShown ? View.VISIBLE : View.GONE);
        weight(guide, undoShown ? 1.25f : 1f);
        weight(undo, 0.875f);
        weight(reset, undoShown ? 0.875f : 1f);
    }

    private static void weight(View v, float weight) {
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) v.getLayoutParams();
        if (lp.weight != weight) {
            lp.weight = weight;
            v.setLayoutParams(lp);
        }
    }

    /** The pictures are drawn in the page's text colour; on a filled button they need the button's own. */
    private static void tintIcon(TextView v, int color) {
        CharSequence text = v.getText();
        if (!(text instanceof android.text.Spanned)) return;
        for (android.text.style.ImageSpan span : ((android.text.Spanned) text).getSpans(0, text.length(),
                android.text.style.ImageSpan.class)) {
            span.getDrawable().setTint(color);
        }
        v.invalidate();
    }

    /** The picture of withIcon() is no text: a disabled button's grey does not reach it by itself. */
    static void dimIcon(TextView v, boolean dim) {
        CharSequence text = v.getText();
        if (!(text instanceof android.text.Spanned)) return;
        for (android.text.style.ImageSpan span : ((android.text.Spanned) text).getSpans(0, text.length(),
                android.text.style.ImageSpan.class)) {
            span.getDrawable().setAlpha(dim ? 97 : 255); // 38 %, Material's disabled text
        }
        v.invalidate();
    }

    /**
     * Takes back the last count (18.11.2026): its quantity, or the line when that was its only
     * one, and what the statistics counted for it. Gone after any other change to the list.
     */
    private void undoLast() {
        String label = lastCount.label(session);
        LastCount.Learned lesson = lastCount.learned();
        if (!lastCount.takeBack(session, stats)) {
            refresh(); // no longer the last change: the button goes grey, nothing is touched
            return;
        }
        statsDirty = true;
        saveFailShown = false;
        if (!saveCount()) { // the failure is on the screen; what the count taught follows the next save
            if (lesson != null) {
                DepositRules.Rule taught = rules.lookup(lesson.code);
                lessonAfterSave = () -> {
                    if (rules.lookup(lesson.code) == taught) undoLesson(lesson); // not changed meanwhile
                };
            }
            scanner.forgetLastCode();
            refresh();
            return;
        }
        // A barcode this count taught is forgotten again, or its earlier lesson comes back, so the
        // next scan asks again (F-012, decided 19.11.2026).
        String also = lesson == null ? null : undoLesson(lesson);
        scanner.forgetLastCode(); // the bottle taken back can be scanned again right away
        refresh();
        buzz();
        if (screenReaderOn()) {
            // One announcement with the new total instead of a toast read on top of it.
            speak(getString(R.string.say_took_back, label, money(session.totalCents())) + (also == null ? "" : ". " + also));
        } else {
            Toast.makeText(this, getString(R.string.took_back_fmt, label) + (also == null ? "" : "\n" + also),
                    also == null ? Toast.LENGTH_SHORT : Toast.LENGTH_LONG).show();
        }
    }

    /** What to tell about it, or null when nothing changed. */
    private String undoLesson(LastCount.Learned lesson) {
        if (lesson.had) {
            rules.learn(lesson.code, lesson.cents, nameToLearn(lesson.name), lesson.crate, lesson.origin);
            return getString(R.string.undo_lesson_back);
        }
        saveFailShown = false;
        return rules.forget(lesson.code) ? forgottenText(lesson.code, R.string.undo_lesson_gone) : null;
    }

    /**
     * "Type code": the digits under the stripes, for a label the camera cannot read (18.11.2026).
     * The check digit is checked as for a scan (ProductCode); a right number then goes exactly the
     * way a camera read goes (countCode), but counts as "by hand" in the statistics. `sample`
     * (page check only) fills the field and shows its error, so that text is measured too.
     */
    private void typeCode(String sample) {
        if (openDialog != null && openDialog.isShowing()) return;
        if (opening == 0) countedBehind = null; // not while the last typed one is still on its way
        final EditText field = new com.google.android.material.textfield.TextInputEditText(this);
        field.setSingleLine(true);
        // Keep the numeric keyboard without its lossy key listener. Validate the entire
        // paste on OK so a valid prefix of a longer code cannot count (C-023).
        field.setRawInputType(InputType.TYPE_CLASS_NUMBER);
        field.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        field.setFilters(new android.text.InputFilter[]{(in, start, end, dest, dstart, dend) -> {
            String input = in.subSequence(start, end).toString();
            String normalized = ProductCode.normalizeInput(input);
            return input.equals(normalized) ? null : normalized;
        }});
        final com.google.android.material.textfield.TextInputLayout box = boxed(this, field, R.string.type_code_field);
        android.widget.FrameLayout wrap = new android.widget.FrameLayout(this);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        wrap.setPadding(pad, pad / 2, pad, 0);
        wrap.addView(box);
        scanner.setPaused(true);
        final AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.type_code_title)
                .setView(wrap)
                .setPositiveButton(R.string.ok, null) // set below: a wrong number keeps the window open
                .setNegativeButton(R.string.cancel, null)
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        if (openDialog == d) openDialog = null;
                        scanner.setPaused(false);
                    }
                })
                .create();
        // The keyboard comes up with it; not during the page check, which measures the window alone.
        if (pageCheck == null) {
            dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        }
        field.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence t, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence t, int start, int before, int count) { }
            @Override public void afterTextChanged(android.text.Editable e) {
                box.setError(null); // the error belongs to the number it was about
            }
        });
        openDialog = dialog;
        dialog.show();
        final boolean[] sent = {false};   // one OK, one count: Enter, a double tap (F-009, 19.11.2026)
        final Runnable check = new Runnable() {
            @Override public void run() {
                if (sent[0]) return;
                String digits = field.getText().toString();
                int problem = ProductCode.typedProblem(digits);
                if (problem != ProductCode.TYPED_OK) {
                    String why = getString(problem == ProductCode.TYPED_CHECK ? R.string.type_code_check
                            : problem == ProductCode.TYPED_CASE ? R.string.type_code_case : R.string.type_code_length);
                    box.setError(why); // TextInputLayout reads its error out to TalkBack itself
                    return;
                }
                final String code = ProductCode.typed(digits);
                sent[0] = true;
                dialog.dismiss();
                if (pageCheck == null) countTyped(code);
            }
        };
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                check.run();
            }
        });
        field.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int action, android.view.KeyEvent event) {
                // The keyboard's "Done", or Enter on a real keyboard once: that one calls here for
                // its press and again for its release (F-009). The release is taken, not passed on.
                boolean enter = event != null && event.getKeyCode() == android.view.KeyEvent.KEYCODE_ENTER;
                if (action == android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                        || (enter && event.getAction() == android.view.KeyEvent.ACTION_DOWN)) {
                    check.run();
                    return true;
                }
                return enter;
            }
        });
        if (sample != null) {
            field.setText(sample);
            check.run();
        }
        field.requestFocus();
    }

    /**
     * Once its window is gone, as a camera read would come: the new-barcode question would not open
     * over that one. Typed, so "by hand" in the statistics, for this count alone (F-010); not when
     * the app was left meanwhile (F-005). `opening` keeps waiting windows and camera reads from
     * getting in between. A barcode that opens a window of its own waits for one the user opened in
     * that moment, and for a check still running: it used to take that bottle's place.
     */
    private void countTyped(final String code) {
        opening++;
        listView.postDelayed(new Runnable() {
            private boolean waiting;

            @Override public void run() {
                String behind = null;
                if (!waiting) {
                    opening--;
                    behind = countedBehind; // of the window this one was typed in, not of a later one
                    countedBehind = null;
                }
                waiting = true;
                if (!mayShow()) return;
                // The bottle being checked was typed as well: its question is on its way, one count.
                if (CountSession.sameCode(code, checking)) return;
                if (CountSession.sameCode(code, behind)) return; // the extra source counted it while it was typed
                DepositRules.Rule rule = rules.lookup(code);
                boolean asks = checkOnly || rule == null || rule.cents == DepositRules.NONE;
                if (asks && (windowOpen() || opening > 0 || checking != null)) listView.postDelayed(this, 200);
                else countCode(code, false);
            }
        }, 150);
    }

    /** "12 items · 2 crates": bottles and crates apart, since a crate is no bottle. */
    private String countText() {
        long items = session.itemCount(), crates = session.crateCount();
        if (items == 0 && crates == 0) return getString(R.string.items_none);
        String b = getResources().getQuantityString(R.plurals.items, pluralCount(items), items);
        String c = getResources().getQuantityString(R.plurals.crates, pluralCount(crates), crates);
        return crates == 0 ? b : items == 0 ? c : b + " · " + c;
    }

    private void editLine(final CountSession.Line line) {
        if (openDialog != null && openDialog.isShowing()) return; // one window at a time (review 28.11.2026, F-003)
        final List<String> labels = new ArrayList<String>();
        final List<Integer> actions = new ArrayList<Integer>();
        labels.add(getString(R.string.change_deposit));
        actions.add(2);
        labels.add(getString(R.string.rename_line));
        actions.add(5);
        labels.add(getString(R.string.remove_line));
        actions.add(3);
        if (rules.isLearned(line.code)) {
            labels.add(getString(R.string.forget_code));
            actions.add(4);
        }
        // A hand-added line ("manual-8") has no barcode to copy or look up (FEAT-004).
        final boolean hasBarcode = SavedNames.isCode(line.code);
        if (hasBarcode) {
            labels.add(getString(R.string.copy_barcode));
            actions.add(6);
            labels.add(getString(R.string.off_open));
            actions.add(7);
        }

        scanner.setPaused(true);
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(line.name)
                .setItems(labels.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        switch (actions.get(which)) {
                            case 2:
                                openLater(new Runnable() {
                                    @Override public void run() {
                                        changeDeposit(line);
                                    }
                                });
                                return;
                            case 5:
                                openLater(new Runnable() {
                                    @Override public void run() {
                                        renameLine(line);
                                    }
                                });
                                return;
                            case 6:
                                copyBarcode(line.code);
                                return;
                            case 7:
                                openOnFoodFacts(line.code);
                                return;
                            case 3:
                                session.remove(line);
                                countStats(line.bookings(), line.crate, line.cents, -1);
                                lastCount.forget();
                                break;
                            case 4:
                                lastCount.rulesChanged(); // forgotten on purpose: undo must not bring it back
                                saveFailShown = false;
                                if (rules.forget(line.code)) {
                                    Toast.makeText(MainActivity.this, forgottenText(line.code, R.string.forgotten),
                                            Toast.LENGTH_SHORT).show();
                                }
                                break;
                            default:
                                break;
                        }
                        saveCount();
                        refresh();
                    }
                })
                .setNegativeButton(R.string.close, null)
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        if (openDialog == d) openDialog = null;
                        scanner.setPaused(false);
                        scanner.forgetLastCode();
                    }
                })
                .create();
        openDialog = dialog;
        dialog.show();
    }

    /**
     * The user's own name for a line, kept for the next scan when the barcode was taught. Stays
     * on the phone like everything the user teaches. An empty field goes back to "Unknown product".
     */
    private void renameLine(final CountSession.Line line) {
        renameCode(line.code, line.name, null);
    }

    /**
     * The name of a line whose typed name was cleared: a line the app names itself (bottles by
     * hand, a preset crate) gets that name back in today's language, which follows later language
     * changes; anything else its stand-in (review 28.11.2026, F-005).
     */
    private String cleared(CountSession.Line l) {
        String own = builtInName(this, l.code, Locale.getDefault());
        return own != null ? own : standIn(l.crate);
    }

    /** Renames every list line of `code` and, when it was taught, the learned entry too. */
    private void renameCode(final String code, String current, final Runnable after) {
        final EditText field = new com.google.android.material.textfield.TextInputEditText(this);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        // "Crate" is offered for editing; "Unknown product" is not, it only stands in for a name.
        if (current != null && !current.trim().isEmpty() && !isPlaceholder(current)) {
            field.setText(current);
            field.setSelection(field.length());
        }
        final boolean nameless = field.length() == 0;
        android.widget.FrameLayout wrap = new android.widget.FrameLayout(this);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        wrap.setPadding(pad, pad / 2, pad, 0);
        wrap.addView(boxed(this, field, R.string.name_field));
        scanner.setPaused(true);
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.rename_line)
                .setView(wrap)
                .setPositiveButton(R.string.ok, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        String typed = SavedNames.cutName(field.getText().toString()); // as it is kept
                        // Empty as it was: a name that arrived while the window was open stays.
                        if (typed.isEmpty() && nameless) return;
                        lastCount.forget(); // an edit of the list ends what "Undo last" may take back
                        saveFailShown = false;
                        if (typed.isEmpty() && names.get(code) != null && !names.remove(code)) return;
                        for (CountSession.Line l : session.lines()) {
                            if (CountSession.sameCode(l.code, code)) l.name = typed.isEmpty() ? cleared(l) : typed;
                        }
                        // Kept for the next scan, also of a barcode from the list; an empty field
                        // drops the kept name, so the online one may come back (18.11.2026).
                        lookup.forget(code); // Drop pre-edit answers for both barcode forms (C-016).
                        if (!typed.isEmpty()) names.remember(code, typed, true);
                        if (rules.isLearned(code)) {
                            DepositRules.Rule r = rules.lookup(code);
                            rules.learn(code, r.cents, nameToLearn(typed), r.crate);
                        }
                        saveCount();
                        refresh();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        if (openDialog == d) openDialog = null;
                        scanner.setPaused(false);
                        scanner.forgetLastCode();
                        // Back to the page it came from also after Cancel or a tap outside (18.11.2026).
                        if (after != null) backTo(d, after);
                    }
                })
                .create();
        dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        openDialog = dialog;
        dialog.show();
        field.requestFocus();
    }

    private void changeDeposit(final CountSession.Line line) {
        // The camera rests while the window is open, as in every other one (F-020, 19.11.2026).
        scanner.setPaused(true);
        final int crateCents = CrateSheet.crateValue(store);
        final int[] values = {DepositRules.REUSABLE_SMALL, DepositRules.REUSABLE,
                DepositRules.SINGLE_USE, crateCents};
        String[] labels = {getString(R.string.d8), getString(R.string.d15),
                getString(R.string.d25), getString(R.string.d_crate_fmt, money(crateCents))};
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.change_deposit)
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        int cents = values[which];
                        boolean crate = which == 3;
                        lastCount.forget();
                        // The same again is no change: pieces without a month would move to another one.
                        if (cents != line.cents || crate != line.crate) {
                            countStats(line.bookings(), line.crate, line.cents, -1);
                            countStats(line.bookings(), crate, cents, 1);
                        }
                        // A stand-in follows the kind: a bottle is not called "Crate", nor the other way round.
                        if (isBarcode(line.code) && !hasName(line.name)) line.name = standIn(crate);
                        if (!session.setDeposit(line, cents, crate, MainActivity.this::hasName,
                                isBarcode(line.code) ? CountSession.LEARNED : CountSession.HAND)) quantityLimit();
                        // A correction is also a lesson: remember it for the next scan.
                        if (isBarcode(line.code)) {
                            rules.learn(line.code, cents, nameToLearn(line.name), crate, DepositRules.ORIGIN_TAPPED);
                        }
                        saveCount();
                        refresh();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        if (openDialog == d) openDialog = null;
                        scanner.setPaused(false);
                        scanner.forgetLastCode();
                    }
                })
                .create();
        openDialog = dialog;
        dialog.show();
        crateChoiceOff(dialog, 3, crateCents);
    }

    /**
     * There is only ever the current list. Reset clears it at once, without a question — a
     * tap too many is undone with the same button, which reads "Undo reset" until the next
     * bottle is counted. The cleared list waits in undo.json, so the undo survives a restart.
     */
    private void resetOrUndo() {
        saveFailShown = false; // Each explicit reset must surface its own failure (C-001).
        if (statsDirty && !saveCount()) return;
        if (session.isEmpty()) {
            // A damaged undo.json is recovered from its backup like the list itself (Store.load).
            CountSession kept = store.load(UNDO_FILE, CountSession::parse);
            if (kept == null) {
                store.delete(UNDO_FILE); // damaged with its backup too: no "Undo reset" any more
                refresh();
                Toast.makeText(this, R.string.already_empty, Toast.LENGTH_SHORT).show();
                return;
            }
            // The entry this reset made goes again (FEAT-006), also when the history was switched off
            // since. It goes first: a failure here leaves list, undo and history as they are.
            History without = history.copy();
            boolean entryGoes = without.undoReset();
            if (entryGoes && !without.save(store)) return;
            if (!store.replaceList(() -> kept.save(store), () -> store.delete(UNDO_FILE))) {
                if (entryGoes) history.save(store);
                return;
            }
            history = without;
            lastCount.forget();
            session = kept;
            renameBuiltInLines();
            refresh();
            Toast.makeText(this, R.string.reset_undone, Toast.LENGTH_SHORT).show();
            return;
        }
        CountSession empty = new CountSession();
        if (!store.write(UNDO_FILE, session.toJson().toString())) return;
        resetEnds = false; // undo.json now belongs to this reset
        if (!empty.save(store)) {
            store.delete(UNDO_FILE); // nothing was cleared, so there is nothing to bring back later
            return;
        }
        lastCount.forget();
        // One entry per finished list, only while "Keep a history" is on (default off, FEAT-006).
        boolean historyFile = historyOn() || !history.isEmpty() || history.pending != 0;
        History with = history.copy();
        if (historyOn()) with.add(System.currentTimeMillis(), session.totalCents(), session.itemCount(),
                session.crateCount());
        else with.noEntry();
        boolean saved = !historyFile || with.save(store);
        if (saved) history = with;
        else history.noEntry(); // undoing this reset must not remove an earlier return
        session = empty;
        refresh();
        if (saved) Toast.makeText(this, R.string.reset_done, Toast.LENGTH_SHORT).show();
    }

    /**
     * Where the shipped knowledge comes from — the Open Database License asks for the credit,
     * and the two counts answer the question the list itself raises: how much does it know?
     */
    private void showAbout() {
        if (openDialog != null && openDialog.isShowing()) return; // one window at a time (review 28.11.2026, F-003)
        scanner.setPaused(true);
        float density = getResources().getDisplayMetrics().density;
        int pad = (int) (20 * density);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(pad, pad / 2, pad, 0);
        TextView body = new TextView(this);
        body.setText(getString(R.string.about_body, rules.shippedCount(), rules.learnedCount())
                + "\n\n" + getString(R.string.about_vibe));
        body.setTextColor(getColor(R.color.text));
        body.setTextSize(15);
        wrap.addView(body);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = (int) (12 * density);
        Button privacy = sheetButton(R.drawable.ic_h_lock, R.string.privacy_open);
        wrap.addView(privacy, bp);
        Button report = sheetButton(R.drawable.ic_b_book, R.string.report_translation);
        wrap.addView(report, bp);
        Button licenses = sheetButton(R.drawable.ic_b_info, R.string.licenses_open);
        wrap.addView(licenses, bp);
        TextView welcome = new TextView(this);
        welcome.setText(R.string.translations_welcome);
        welcome.setTextColor(getColor(R.color.text_dim));
        welcome.setTextSize(13);
        welcome.setPadding(0, (int) (6 * density), 0, (int) (8 * density));
        wrap.addView(welcome);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(wrap);
        final AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.about_title)
                .setView(scroll)
                .setPositiveButton(R.string.close, null)
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        if (openDialog == d) openDialog = null;
                        scanner.setPaused(false);
                    }
                })
                .create();
        privacy.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dialog.dismiss();
                openLater(new Runnable() {
                    @Override public void run() {
                        showPrivacy();
                    }
                });
            }
        });
        report.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                reportTranslation();
            }
        });
        licenses.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                dialog.dismiss();
                openLater(new Runnable() {
                    @Override public void run() {
                        showLicenses();
                    }
                });
            }
        });
        openDialog = dialog;
        dialog.show();
    }

    /** Privacy and Licenses are opened from About; closing them leads back there. */
    private final Runnable backToAbout = new Runnable() {
        @Override public void run() {
            showAbout();
        }
    };

    /**
     * Who made what and under which license, then the two license texts in full, as the
     * Apache License asks (section 4a) and as the GPL is meant to travel. The texts are the
     * English originals from apache.org and gnu.org; only the introduction is translated.
     */
    private void showLicenses() {
        scanner.setPaused(true);
        float density = getResources().getDisplayMetrics().density;
        int pad = (int) (20 * density);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(pad, pad / 2, pad, pad / 2);
        TextView intro = new TextView(this);
        intro.setText(getString(R.string.lic_intro) + "\n\n" + getString(R.string.lic_originals));
        intro.setTextColor(getColor(R.color.text));
        intro.setTextSize(15);
        addLinks(intro);
        wrap.addView(intro);
        for (int raw : new int[]{R.raw.license_apache2, R.raw.license_gpl3}) {
            TextView text = new TextView(this);
            text.setText(readRaw(raw));
            text.setTextColor(getColor(R.color.text_dim));
            text.setTextSize(11);
            text.setTypeface(android.graphics.Typeface.MONOSPACE);
            text.setTextDirection(View.TEXT_DIRECTION_LTR);
            text.setPadding(0, (int) (16 * density), 0, 0);
            wrap.addView(text);
        }
        ScrollView scroll = new ScrollView(this);
        scroll.addView(wrap);
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.licenses_open)
                .setView(scroll)
                .setPositiveButton(R.string.ok, null)
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        if (openDialog == d) openDialog = null;
                        scanner.setPaused(false);
                        backTo(d, backToAbout);
                    }
                })
                .create();
        openDialog = dialog;
        dialog.show();
    }

    /** A text file from res/raw, as it is (UTF-8). */
    private String readRaw(int id) {
        try (java.io.InputStream in = getResources().openRawResource(id)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
            return out.toString("UTF-8");
        } catch (java.io.IOException e) {
            return "";
        }
    }

    /** A full-width button with a picture, as in Settings. */
    /** Marks a half-width button: its label may take two lines (LayoutCheck allows that). */
    static final String TILE = "tile";

    /** Told which design was tapped (0 system, 1 light, 2 dark, 3 black). */
    interface ThemePicked {
        /** False when the choice could not be saved: the one before stays marked. */
        boolean picked(int index);
    }

    /**
     * The four design choices, two to a row as in the rest of Settings (four in one row did not
     * fit "Systemstandard" or "Selon le système"). The chosen one is checked and gets the accent
     * ring, like the picked value in the crate window.
     */
    static LinearLayout themeRow(Context ctx, int now, final ThemePicked listener) {
        int[] themeNames = {R.string.theme_system, R.string.theme_light, R.string.theme_dark, R.string.theme_black};
        final com.google.android.material.button.MaterialButton[] all =
                new com.google.android.material.button.MaterialButton[themeNames.length];
        final int[] chosen = {now};
        for (int i = 0; i < all.length; i++) {
            final int index = i;
            final com.google.android.material.button.MaterialButton b = dialogButton(ctx, false);
            b.setId(1000 + i);
            b.setText(themeNames[i]);
            b.setCheckable(true); // read out as checked or not checked
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (listener == null || listener.picked(index)) chosen[0] = index;
                    markTheme(ctx, all, chosen[0]);
                }
            });
            all[i] = b;
        }
        markTheme(ctx, all, now);
        LinearLayout rows = new LinearLayout(ctx);
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.addView(pair(ctx, all[0], all[1]));
        LinearLayout.LayoutParams second = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        second.topMargin = (int) (6 * ctx.getResources().getDisplayMetrics().density);
        rows.addView(pair(ctx, all[2], all[3]), second);
        return rows;
    }

    private static void markTheme(Context ctx, com.google.android.material.button.MaterialButton[] all, int picked) {
        int ring = (int) (2 * ctx.getResources().getDisplayMetrics().density);
        for (int i = 0; i < all.length; i++) {
            all[i].setChecked(i == picked);
            all[i].setStrokeColor(android.content.res.ColorStateList.valueOf(ctx.getColor(R.color.accent)));
            all[i].setStrokeWidth(i == picked ? ring : 0);
            all[i].setTypeface(i == picked ? android.graphics.Typeface.DEFAULT_BOLD : android.graphics.Typeface.DEFAULT);
        }
    }

    /** Two buttons side by side, equally wide and equally tall. */
    static LinearLayout pair(Context ctx, Button a, Button b) {
        // Both as tall as the taller one. MATCH_PARENT did that too, but a label that shrinks to
        // fit (auto-size) came out a few pixels taller than the row and lost its bottom edge.
        LinearLayout row = new LinearLayout(ctx) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                super.onMeasure(widthSpec, heightSpec);
                int tallest = 0;
                for (int i = 0; i < getChildCount(); i++) tallest = Math.max(tallest, getChildAt(i).getMeasuredHeight());
                for (int i = 0; i < getChildCount(); i++) {
                    View c = getChildAt(i);
                    c.measure(MeasureSpec.makeMeasureSpec(c.getMeasuredWidth(), MeasureSpec.EXACTLY),
                            MeasureSpec.makeMeasureSpec(tallest, MeasureSpec.EXACTLY));
                }
                setMeasuredDimension(getMeasuredWidth(), tallest + getPaddingTop() + getPaddingBottom());
            }
        };
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        int gap = (int) (8 * ctx.getResources().getDisplayMetrics().density);
        LinearLayout.LayoutParams la = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        la.setMarginEnd(gap / 2);
        LinearLayout.LayoutParams lb = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        lb.setMarginStart(gap / 2);
        // A little smaller and with less side padding, so long labels (French, Russian at large
        // font) stay within two lines.
        for (Button t : new Button[]{a, b}) {
            t.setTag(TILE);
            t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13);
            // At a large font size long labels shrink to stay within two lines, and a long word
            // is split at a syllable with a hyphen.
            t.setMaxLines(2);
            t.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_FULL);
            t.setAutoSizeTextTypeUniformWithConfiguration(10, 13, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
            t.setPadding(gap, t.getPaddingTop(), gap, t.getPaddingBottom());
            // The picture was sized for the old letters (withIcon); shrink it along.
            if (t.getText() instanceof android.text.Spanned) {
                android.text.Spanned text = (android.text.Spanned) t.getText();
                int size = Math.round(t.getTextSize() * 1.25f);
                for (android.text.style.ImageSpan span : text.getSpans(0, text.length(),
                        android.text.style.ImageSpan.class)) {
                    span.getDrawable().setBounds(0, 0, size, size);
                }
                t.setText(text);
            }
        }
        row.addView(a, la);
        row.addView(b, lb);
        return row;
    }

    /**
     * A window's explaining text inside the window's own scrolling content. Material windows give a
     * message and a custom part separate room, and at large font sizes the custom part was squeezed.
     */
    TextView dialogText(CharSequence text) {
        TextView t = new TextView(this);
        t.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium);
        t.setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant, 0));
        t.setText(text);
        t.setPadding(0, 0, 0, (int) (8 * getResources().getDisplayMetrics().density));
        return t;
    }

    ScrollView scrolling(View content) {
        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);
        return scroll;
    }

    private Button sheetButton(int icon, int text) {
        return sheetButton(this, icon, getString(text));
    }

    /**
     * A full-width button with a picture (Settings, About). One line in every language: Material's
     * letters are a little wider, and a long label ("Сообщить об ошибке перевода" at large font)
     * shrinks a little instead of wrapping.
     */
    static Button sheetButton(Context ctx, int icon, CharSequence text) {
        Button b = dialogButton(ctx, false);
        b.setMaxLines(1);
        b.setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        withIcon(ctx, b, icon, text);
        return b;
    }

    /** A Material button for the windows: tonal, or filled for a page's one main action. */
    static com.google.android.material.button.MaterialButton dialogButton(Context ctx, boolean filled) {
        com.google.android.material.button.MaterialButton b = new com.google.android.material.button.MaterialButton(
                ctx, null, filled ? com.google.android.material.R.attr.materialButtonStyle
                        : com.google.android.material.R.attr.materialButtonTonalStyle);
        float density = ctx.getResources().getDisplayMetrics().density;
        // Same letters and nearly the same room as the plain buttons before, so long words still fit.
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setLetterSpacing(0);
        b.setMinHeight((int) (48 * density));
        b.setMaxWidth(Integer.MAX_VALUE); // Material stops at 320 dp; rows here are full width
        b.setInsetTop((int) (2 * density));
        b.setInsetBottom((int) (2 * density));
        b.setPadding((int) (8 * density), b.getPaddingTop(), (int) (8 * density), b.getPaddingBottom());
        return b;
    }

    /** A page swapped inside a scrolling window starts at its top, also when it lies further down in it. */
    static void scrollToTop(View page) {
        if (!page.isLaidOut()) return;
        int top = 0;
        for (View v = page; v.getParent() instanceof View; v = (View) v.getParent()) {
            top += v.getTop();
            if (v.getParent() instanceof ScrollView) {
                View scroll = (View) v.getParent();
                if (scroll.getScrollY() > top) scroll.scrollTo(0, top);
                return;
            }
        }
    }

    /**
     * A text field with its label in a Material outline. The label goes on the box, not the field.
     * None of the app's fields is a login or an address: the phone's autofill service stays out.
     */
    static com.google.android.material.textfield.TextInputLayout boxed(Context ctx, EditText field, int label) {
        field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        com.google.android.material.textfield.TextInputLayout box = new com.google.android.material.textfield.TextInputLayout(
                ctx, null, com.google.android.material.R.attr.textInputOutlinedStyle);
        if (label != 0) box.setHint(label);
        box.addView(field, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return box;
    }

    /** Where the source code lives; the issue pages answer only once the repository is public. */
    static final String REPO_URL = "https://github.com/passport0819/pfand-counter";

    /** The language the texts are in: English on a phone set to one the app does not speak. */
    private String shownLanguage() {
        Locale first = getResources().getConfiguration().getLocales().get(0);
        return java.util.Arrays.asList(LANGUAGES).contains(first.getLanguage()) ? first.toLanguageTag() : "en";
    }

    /**
     * Opens a new issue on GitHub with the shown language filled in. Nothing is sent by the app:
     * the browser shows the form, and the user decides whether to send it.
     */
    private void reportTranslation() {
        String lang = shownLanguage();
        String body = "Language: " + lang + "\n\nWhere in the app:\n\nWhat it says:\n\nWhat it should say:\n";
        android.net.Uri uri = android.net.Uri.parse(REPO_URL + "/issues/new").buildUpon()
                .appendQueryParameter("title", "Translation mistake (" + lang + ")")
                .appendQueryParameter("body", body)
                .build();
        openOutside(new Intent(Intent.ACTION_VIEW, uri), R.string.no_browser);
    }

    /** The second tap of a double tap, before the other app covers this one: it opened everything twice. */
    private boolean tappedAgain() {
        long now = android.os.SystemClock.uptimeMillis();
        if (now - outsideAt < 1000) return true;
        outsideAt = now;
        return false;
    }

    /** Hands an address to another app (browser, map); says so plainly if there is none. */
    private void openOutside(Intent intent, int missing) {
        if (tappedAgain()) return;
        try {
            startActivity(intent);
        } catch (android.content.ActivityNotFoundException e) {
            Toast.makeText(this, missing, Toast.LENGTH_LONG).show();
        }
    }

    /**
     * Which shop to search for: a supermarket, or a beverage store / return machine. With crates
     * in the list the second is preselected, since crates go back to a beverage store (FEAT-014).
     */
    private void showMapChoice() {
        if (openDialog != null && openDialog.isShowing()) return;
        scanner.setPaused(true);
        final int[] pick = {session.crateCount() > 0 ? 1 : 0};
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.map_choice_title)
                .setSingleChoiceItems(new String[]{getString(R.string.map_supermarket), getString(R.string.map_drinks)},
                        pick[0], new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int which) {
                                pick[0] = which;
                            }
                        })
                .setPositiveButton(R.string.map_go, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        openMapSearch(pick[0] == 1 ? R.string.map_query_drinks : R.string.map_query);
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        if (openDialog == d) openDialog = null;
                        scanner.setPaused(false);
                    }
                })
                .create();
        openDialog = dialog;
        dialog.show();
    }

    /**
     * "Supermarket nearby": the phone's map app searches for supermarkets. The app itself never
     * learns where the phone is and needs no location permission; the map app does the finding.
     */
    private void openMapSearch(int query) {
        android.net.Uri uri = android.net.Uri.parse("geo:0,0?q=" + android.net.Uri.encode(getString(query)));
        openOutside(new Intent(Intent.ACTION_VIEW, uri), R.string.no_map_app);
    }

    /** The privacy notice, card by card; the same text stands in PRIVACY.md in the repository. */
    private void showPrivacy() {
        showCards(R.string.privacy_title, join(new int[][]{
                {R.drawable.ic_h_lock, R.string.pv_short_t, R.string.pv_short},
                {R.drawable.ic_h_scan, R.string.pv_camera_t, R.string.pv_camera},
                {R.drawable.ic_g_glass, R.string.pv_off_t, R.string.pv_off},
        }, addon.privacyCards(), new int[][]{
                {R.drawable.ic_b_share, R.string.pv_out_t, R.string.pv_out},
                {R.drawable.ic_h_list, R.string.pv_stored_t, R.string.pv_stored},
                {R.drawable.ic_g_none, R.string.pv_not_t, R.string.pv_not},
                {R.drawable.ic_b_info, R.string.pv_rights_t, R.string.pv_rights},
        }), R.string.pv_contact, backToAbout);
    }

    /**
     * The count as plain text for any app that takes it — a messenger, notes, e-mail: the total,
     * the breakdown by deposit, then line by line. Nothing leaves the phone unless the user picks
     * where it goes.
     */
    private void shareCount() {
        if (tappedAgain()) return;
        StringBuilder text = new StringBuilder()
                .append(getString(R.string.share_intro)).append("\n\n")
                .append(getString(R.string.total_label)).append(": ").append(money(session.totalCents()))
                .append(" (").append(countText()).append(")\n")
                .append(session.breakdown(getString(R.string.crate_tag))).append("\n");
        for (CountSession.Line line : session.lines()) {
            String name = line.name == null || line.name.isEmpty() ? getString(R.string.unknown_product) : line.name;
            text.append("\n").append(line.qty).append(" × ").append(name).append(" · ")
                    .append(money(line.cents)).append(" = ").append(money(line.value()));
        }
        text.append("\n\n").append(getString(R.string.share_footer));
        Intent send = new Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, text.toString());
        startActivity(Intent.createChooser(send, getString(R.string.share_title)));
    }

    /**
     * Screen readers read the arrow in "Not sure? ›" out loud; the spoken label leaves it off.
     * Called again whenever such a button changes its text.
     */
    /**
     * A small picture in front of a button's words, so the button reads without the language too.
     * The picture sits in the text itself, so it stays next to centred words, follows right-to-left
     * order and shrinks with them; screen readers hear only the words.
     */
    void withIcon(TextView v, int icon, CharSequence label) {
        withIcon(this, v, icon, label);
    }

    static void withIcon(Context ctx, TextView v, int icon, CharSequence label) {
        android.graphics.drawable.Drawable d = ctx.getDrawable(icon).mutate();
        int size = Math.round(v.getTextSize() * 1.25f);
        d.setBounds(0, 0, size, size);
        android.text.SpannableStringBuilder text = new android.text.SpannableStringBuilder("\u00A0\u00A0").append(label);
        // ALIGN_CENTER exists from Android 10; below it the icon sits on the baseline (F-002, 19.11.2026).
        int align = android.os.Build.VERSION.SDK_INT >= 29 ? android.text.style.DynamicDrawableSpan.ALIGN_CENTER
                : android.text.style.DynamicDrawableSpan.ALIGN_BASELINE;
        text.setSpan(new android.text.style.ImageSpan(d, align),
                0, 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        v.setText(text);
        v.setContentDescription(label);
    }

    static void speakPlain(TextView v) {
        v.setContentDescription(v.getText().toString().replace("›", "").replace("‹", "").trim());
    }

    /** German writing, as asked for: 0,15€ — comma, symbol after the number. */
    static String money(int cents) {
        return money((long) cents);
    }

    static String money(long cents) {
        return StatsChart.exact(cents);
    }

    private void quantityLimit() {
        Toast.makeText(this, getString(R.string.qty_limit, CountSession.MAX_QTY), Toast.LENGTH_LONG).show();
    }

    // --- list --------------------------------------------------------------

    /**
     * `rowGone`: the last piece of a row was taken off. Otherwise the same rows show new numbers in
     * place: laying the list out anew takes every row off it for a moment, and a quick next tap
     * already under way on a "+" or "−" was lost with that (25.12.2026).
     */
    private void afterQuantityChange(boolean rowGone) {
        saveCount();
        refreshHead();
        if (rowGone) adapter.notifyDataSetChanged();
        else for (int i = 0; i < listView.getChildCount(); i++) show((Row) listView.getChildAt(i).getTag());
        buzz();
    }

    /** Order of the list: false = the line scanned last on top, true = at the bottom. Kept in ORDER_FILE. */
    private boolean oldestFirst;
    private static final String ORDER_FILE = "order.txt";
    /** The line the last scan or tap went to, lit up until fadeJustCounted runs. */
    private CountSession.Line justCounted;
    private final Runnable fadeJustCounted = new Runnable() {
        @Override public void run() {
            justCounted = null;
            // Only the colours of the rows on screen: laying the list out again would end a tap that
            // is under way on a row's "+" or "−".
            for (int i = 0; i < listView.getChildCount(); i++) light((Row) listView.getChildAt(i).getTag());
        }
    };

    /** A row's views, looked up once, and the line it shows now. */
    private final class Row {
        final View view;
        final TextView qty, name, sub, value;
        final View minus, plus;
        CountSession.Line line;

        Row(View view) {
            this.view = view;
            qty = view.findViewById(R.id.row_qty);
            name = view.findViewById(R.id.row_name);
            sub = view.findViewById(R.id.row_sub);
            value = view.findViewById(R.id.row_value);
            minus = view.findViewById(R.id.row_minus);
            plus = view.findViewById(R.id.row_plus);
            plus.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    onePlus(line);
                }
            });
            minus.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    oneMinus(line);
                }
            });
        }
    }

    private void onePlus(CountSession.Line edited) {
        if (!session.lines().contains(edited)) return; // a tap from before "−" took the row away
        CountSession.Booking more = edited.plus(Stats.month(System.currentTimeMillis()), stats.generation);
        if (more == null) {
            quantityLimit();
            return;
        }
        lastCount.forget();
        countStats(Collections.singletonList(more), edited.crate, edited.cents, 1);
        justCounted = edited;
        listView.removeCallbacks(fadeJustCounted);
        listView.postDelayed(fadeJustCounted, 2500);
        afterQuantityChange(false);
    }

    private void oneMinus(CountSession.Line edited) {
        lastCount.forget();
        countStats(edited.take(1), edited.crate, edited.cents, -1);
        boolean gone = edited.qty <= 0;
        if (gone) session.remove(edited);
        afterQuantityChange(gone);
    }

    /** The line the last scan went to lights up for a moment: did that bottle register? */
    private void light(Row r) {
        boolean lit = r.line == justCounted;
        r.view.setBackgroundColor(lit ? getColor(R.color.accent_dim) : android.graphics.Color.TRANSPARENT);
        // On the lit row its texts take the colour made for that background (F-029, 19.11.2026).
        int onLit = getColor(R.color.on_accent_dim);
        r.qty.setTextColor(lit ? onLit : getColor(R.color.accent));
        r.name.setTextColor(lit ? onLit : getColor(R.color.text));
        r.sub.setTextColor(lit ? onLit : getColor(R.color.text_dim));
        r.value.setTextColor(lit ? onLit : getColor(R.color.text));
    }

    /** Puts the row's line on the screen: colours, texts and what TalkBack says. */
    private void show(Row r) {
        light(r);
        CountSession.Line line = r.line;
        r.qty.setText(line.qty + "x");
        r.name.setText(line.name);
        String each = money(line.cents) + " " + getString(R.string.each);
        String sub;
        if (line.origin == null) {     // a line saved before 18.11.2026: as it was shown then
            String origin = isBarcode(line.code) ? line.code : getString(R.string.added_by_hand);
            if (line.crate) origin += " · " + getString(R.string.crate_name);
            sub = origin + " · " + each;
        } else {
            // Amount and its origin first: a narrow row cuts off the long barcode, not them.
            sub = each + " · " + originText(line.origin, false);
            if (line.crate && !CountSession.CRATE.equals(line.origin)) sub += " · " + getString(R.string.crate_name);
            if (isBarcode(line.code)) sub += " · " + line.code;
        }
        r.sub.setText(sub);
        r.value.setText(money(line.value()));
        r.view.setContentDescription(line.qty + " × " + line.name + ", " + each
                + (line.origin == null ? "" : ", " + originText(line.origin, true)) + ", " + money(line.value()));
        r.minus.setContentDescription(getString(R.string.qty_minus) + ": " + line.name);
        r.plus.setContentDescription(getString(R.string.qty_plus) + ": " + line.name);
    }

    /** The session keeps the last-scanned line first; the other order only reverses the view. */
    private CountSession.Line lineAt(int position) {
        List<CountSession.Line> lines = session.lines();
        return lines.get(oldestFirst ? lines.size() - 1 - position : position);
    }

    private void toggleOrder() {
        oldestFirst = !oldestFirst;
        store.write(ORDER_FILE, oldestFirst ? "oldest" : "newest");
        refresh();
        listView.setSelection(oldestFirst ? adapter.getCount() - 1 : 0);
    }

    /**
     * Where a line's amount came from: one short word on the row ("learned", "list", "by hand",
     * "crate"), so it fits next to the amount at large font; TalkBack says it in full.
     */
    private String originText(String origin, boolean spoken) {
        if (CountSession.LEARNED.equals(origin)) return getString(spoken ? R.string.origin_say_learned : R.string.origin_learned);
        if (CountSession.LIST.equals(origin)) return getString(spoken ? R.string.origin_say_list : R.string.origin_list);
        if (CountSession.CRATE.equals(origin)) return getString(spoken ? R.string.origin_say_crate : R.string.origin_crate);
        return getString(spoken ? R.string.origin_say_hand : R.string.origin_hand);
    }

    private class LineAdapter extends BaseAdapter {
        @Override public int getCount() {
            return session.lines().size();
        }

        @Override public Object getItem(int position) {
            return lineAt(position);
        }

        @Override public long getItemId(int position) {
            return position;
        }

        @Override public View getView(int position, View convertView, ViewGroup parent) {
            View row = convertView;
            if (row == null) {
                row = LayoutInflater.from(MainActivity.this).inflate(R.layout.row, parent, false);
                row.setTag(new Row(row));
            }
            Row r = (Row) row.getTag();
            r.line = lineAt(position);
            show(r);
            return row;
        }
    }
}
