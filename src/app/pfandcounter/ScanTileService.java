package app.pfandcounter;

import android.app.PendingIntent;
import android.content.Intent;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * Quick Settings tile "Scan deposit" (FEAT-003, 25.11.2026): one tap opens the app, whose first
 * screen is the camera. It holds no state and reads nothing; the tile only starts the app.
 */
public class ScanTileService extends TileService {
    @Override public void onStartListening() {
        Tile tile = getQsTile();
        if (tile == null) return;
        tile.setState(Tile.STATE_INACTIVE);   // a launcher, not a switch
        tile.updateTile();
    }

    @Override public void onClick() {
        final Intent open = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        // The camera needs an unlocked phone: ask to unlock first, then start.
        if (isLocked()) {
            unlockAndRun(new Runnable() {
                @Override public void run() {
                    start(open);
                }
            });
        } else {
            start(open);
        }
    }

    // The Intent form is the only one below API 34 and runs only there.
    @SuppressWarnings("deprecation")
    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    private void start(Intent open) {
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            // API 34 takes a PendingIntent (startActivityAndCollapse(Intent) throws from there on).
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, open,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        } else {
            // Android 8 to 13 only know the Intent form (minSdk 26, 19.11.2026).
            startActivityAndCollapse(open);
        }
    }
}
